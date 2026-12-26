package com.bank.cutplan.application.meta;

import com.bank.cutplan.meta.domain.model.CustomField;
import com.bank.cutplan.meta.domain.repository.CustomFieldRepository;
import com.bank.cutplan.meta.domain.repository.TaskCustomValueRepository;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditAction;
import com.bank.cutplan.shared.audit.AuditEntry;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.transaction.annotation.Transactional;

/**
 * 任务级自定义字段取值服务（需求 4.19.3，S-18c2）。
 *
 * <p>三件事放在应用层：
 * <ol>
 *   <li><b>保存即校验</b>（4.19.3）：按 {@code fieldKey} 找到计划内未删的手工字段定义，
 *       用 {@link CustomField#validateValue} 校验；不通过报 {@code E30506} 并点名是哪一列。
 *       未知键报 {@code E30508}——静默收下会变成「库里有值、界面上没有这列」的孤儿数据</li>
 *   <li><b>归一化</b>：NUMBER 存成数值、DATE 存成 {@code yyyy-MM-dd} 文本，
 *       否则 {@code "12"} 与 {@code 12} 在 jsonb 里是两个类型，公式聚合（4.20）会时对时错</li>
 *   <li><b>合并语义 + 审计</b>：本次未出现的键保持原值；显式传 {@code null} 表示清空该列。
 *       审计只记真正变化的键，无变化不写审计（否则每次点保存都多一条空记录）</li>
 * </ol>
 *
 * <p>刻意不检查编辑锁：字段取值是元数据录入，不是排程时间改动；
 * 上锁会让「别人只是打开着任务抽屉」就录不进值。版本号也不参与——本表没有 version 列。
 */
public class CustomFieldValueService {

    private final TaskCustomValueRepository valueRepository;
    private final CustomFieldRepository fieldRepository;
    private final TaskRepository taskRepository;
    private final PlanRepository planRepository;
    private final AuditLogRepository auditLog;

    public CustomFieldValueService(TaskCustomValueRepository valueRepository,
                                   CustomFieldRepository fieldRepository,
                                   TaskRepository taskRepository,
                                   PlanRepository planRepository,
                                   AuditLogRepository auditLog) {
        this.valueRepository = Objects.requireNonNull(valueRepository, "valueRepository");
        this.fieldRepository = Objects.requireNonNull(fieldRepository, "fieldRepository");
        this.taskRepository = Objects.requireNonNull(taskRepository, "taskRepository");
        this.planRepository = Objects.requireNonNull(planRepository, "planRepository");
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
    }

    /** 读某任务的自定义字段取值（空表示从未录入）。 */
    public Map<String, Object> list(long planId, long taskPk) {
        requireTaskInPlan(planId, taskPk);
        return valueRepository.findByTask(taskPk);
    }

    /**
     * 录入/修正若干列取值（部分更新语义）。
     *
     * @param planId     计划主键
     * @param taskPk     任务主键
     * @param incoming   本次提交的键值；值为 {@code null} 表示清空该列
     * @param operatorId 操作人；{@code null} 或 ≤0 时不写审计（口径同 TaskCommandService）
     * @return 合并后的完整取值
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> save(long planId, long taskPk, Map<String, Object> incoming,
                                    Long operatorId) {
        requireEditablePlan(planId);
        requireTaskInPlan(planId, taskPk);
        if (incoming == null) {
            throw new BusinessException(ErrorCode.E30506, "请求体不能为空");
        }
        Map<String, CustomField> definitions = new LinkedHashMap<>();
        for (CustomField field : fieldRepository.listByPlan(planId)) {
            definitions.put(field.fieldKey(), field);
        }
        Map<String, Object> merged = new LinkedHashMap<>(valueRepository.findByTask(taskPk));
        Map<String, Object> before = new LinkedHashMap<>();
        Map<String, Object> after = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : incoming.entrySet()) {
            String key = entry.getKey();
            CustomField field = definitions.get(key);
            if (field == null) {
                throw new BusinessException(ErrorCode.E30508, String.valueOf(key));
            }
            Object raw = entry.getValue();
            Object normalized = normalize(field, raw);
            if (Objects.equals(merged.get(key), normalized)) {
                continue;
            }
            before.put(key, merged.getOrDefault(key, ""));
            if (normalized == null) {
                merged.remove(key);
                after.put(key, "cleared");
            } else {
                merged.put(key, normalized);
                after.put(key, normalized);
            }
        }
        if (after.isEmpty()) {
            // 无任何变化：不写库也不写审计（避免「点一次保存多一条空审计」）
            return merged;
        }
        valueRepository.save(taskPk, planId, merged);
        audit(planId, taskPk, before, after, operatorId);
        return merged;
    }

    /** 校验 + 归一化；{@code null}/空白视为清空（非必填通过，必填报 E30506）。 */
    private static Object normalize(CustomField field, Object raw) {
        Object candidate = raw instanceof String text && text.isBlank() ? null : raw;
        String reason = field.validateValue(candidate);
        if (reason != null) {
            throw new BusinessException(ErrorCode.E30506, field.fieldKey() + "：" + reason);
        }
        if (candidate == null) {
            return null;
        }
        return switch (field.fieldType()) {
            case NUMBER -> new BigDecimal(candidate.toString().trim());
            case DATE -> parseDate(field.fieldKey(), candidate);
            case TEXT, ENUM -> candidate.toString();
        };
    }

    private static LocalDate parseDate(String fieldKey, Object raw) {
        if (raw instanceof LocalDate date) {
            return date;
        }
        try {
            return LocalDate.parse(raw.toString().trim());
        } catch (DateTimeParseException e) {
            // 校验器已拦过格式，走到这里只可能是校验器与这里口径不一致（实现缺陷）
            throw new BusinessException(ErrorCode.E30506, fieldKey + "：应为日期（yyyy-MM-dd）");
        }
    }

    private void audit(long planId, long taskPk, Map<String, Object> before,
                       Map<String, Object> after, Long operatorId) {
        if (operatorId == null || operatorId <= 0) {
            return;
        }
        auditLog.write(new AuditEntry(planId, AuditAction.TASK_CHANGE, "TASK_CUSTOM_VALUE",
            String.valueOf(taskPk), before, after, operatorId, AuditEntry.RESULT_SUCCESS));
    }

    private void requireEditablePlan(long planId) {
        Plan plan = planRepository.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        if (plan.status() == PlanStatus.ARCHIVED) {
            throw new BusinessException(ErrorCode.E10001, "计划已归档，不能修改自定义字段值");
        }
    }

    /** 任务必须存在且属于本计划：跨计划录值会把值挂到别的计划的任务上。 */
    private void requireTaskInPlan(long planId, long taskPk) {
        Task task = taskRepository.findById(taskPk)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30222));
        if (task.planId() == null || task.planId() != planId) {
            throw new BusinessException(ErrorCode.E30222);
        }
    }
}