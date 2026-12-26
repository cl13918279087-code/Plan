package com.bank.cutplan.application.meta;

import com.bank.cutplan.formula.domain.model.FormulaColumn;
import com.bank.cutplan.formula.domain.repository.FormulaColumnRepository;
import com.bank.cutplan.formula.domain.service.FormulaColumnGraph;
import com.bank.cutplan.formula.domain.service.FormulaParser;
import com.bank.cutplan.meta.domain.model.CustomField;
import com.bank.cutplan.meta.domain.repository.CustomFieldRepository;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.transaction.annotation.Transactional;

/**
 * 自定义字段定义服务（需求 4.19.2 / 4.19.4，S-18c）。
 *
 * <p>三件事只有放在应用层才做得对：
 * <ol>
 *   <li><b>列键命名空间</b>：手工字段与公式列共用 {@code meta_custom_field} 的
 *       {@code (plan_id, field_key)} 唯一索引。而 {@code CustomFieldRepository.findByPlanAndKey}
 *       只查手工四类（FORMULA 归公式列模型），单靠它查重会漏掉同名公式列 →
 *       插入时撞唯一索引变成 500。这里两边都查，先给出可读的 {@code E30505}</li>
 *   <li><b>删除引用保护</b>（4.19.4）：软删前扫一遍同计划公式列的表达式 AST，
 *       被引用则 {@code E30507} 并点名是哪几个公式列</li>
 *   <li><b>作用域</b>：只接受计划级定义（{@code plan_id} 非空），不做全局字段库，
 *       避免「计划级被全局覆盖」的第二套合并逻辑（4.19.2）</li>
 * </ol>
 *
 * <p>刻意不提供「修改字段」：{@code CustomFieldRepository} 没有 {@code update}，
 * 改名/改类型会让存量任务值变成脏数据（改类型尤其：字符串 {@code "12"} 变成 NUMBER 还能读，
 * 文本列改成 DATE 就整列失效）。要改就是删旧建新，走同一套引用检查。
 */
public class CustomFieldService {

    /** 列键格式与公式列一致（同一个命名空间，规则不能两套）。 */
    private static final String KEY_PATTERN = "^[a-z][a-z0-9_]{0,49}$";

    private final CustomFieldRepository repository;
    private final PlanRepository planRepository;
    private final FormulaColumnRepository formulaColumnRepository;

    public CustomFieldService(CustomFieldRepository repository, PlanRepository planRepository,
                              FormulaColumnRepository formulaColumnRepository) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.planRepository = Objects.requireNonNull(planRepository, "planRepository");
        this.formulaColumnRepository = Objects.requireNonNull(formulaColumnRepository,
            "formulaColumnRepository");
    }

    /** 某计划的全部未删手工字段，按展示顺序。 */
    public List<CustomFieldView> list(long planId) {
        requirePlan(planId);
        return repository.listByPlan(planId).stream().map(CustomFieldView::of).toList();
    }

    /**
     * 新建一个计划级手工字段（追加到展示顺序末尾）。
     *
     * @param planId      计划主键
     * @param command     入参
     * @param operatorId  操作人
     * @return 落库后的定义（含自增主键）
     */
    @Transactional(rollbackFor = Exception.class)
    public CustomFieldView create(long planId, CustomFieldCommand command, long operatorId) {
        requirePlan(planId);
        if (command == null) {
            throw new BusinessException(ErrorCode.E30505, "请求体不能为空");
        }
        String key = command.fieldKey();
        if (key == null || !key.matches(KEY_PATTERN)) {
            throw new BusinessException(ErrorCode.E30505,
                "列键必须以小写字母开头，只含小写字母、数字、下划线，最长 50");
        }
        requireKeyNotTaken(planId, key);
        CustomField field = new CustomField(null, planId, key, command.fieldName(),
            command.fieldType(), command.validation(), nextSortNo(planId));
        return CustomFieldView.of(repository.insert(field, operatorId));
    }

    /**
     * 软删一个字段定义（值保留，历史任务值仍可按 {@code fieldKey} 追溯）。
     *
     * @param planId     计划主键
     * @param fieldId    字段主键
     * @param operatorId 操作人
     */
    @Transactional(rollbackFor = Exception.class)
    public void delete(long planId, long fieldId, long operatorId) {
        requirePlan(planId);
        CustomField field = repository.findById(fieldId)
            .filter(candidate -> candidate.planId() != null && candidate.planId() == planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30508, String.valueOf(fieldId)));
        List<String> blockers = referencingFormulaKeys(planId, field.fieldKey());
        if (!blockers.isEmpty()) {
            throw new BusinessException(ErrorCode.E30507,
                field.fieldKey() + " 被公式列引用：" + String.join("、", blockers));
        }
        if (repository.softDelete(fieldId, operatorId) == 0) {
            // 查到之后被别人删掉：不当作成功，否则调用方以为是自己删的
            throw new BusinessException(ErrorCode.E30508, String.valueOf(fieldId));
        }
    }

    private void requirePlan(long planId) {
        Plan plan = planRepository.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        if (plan.status() == PlanStatus.ARCHIVED) {
            throw new BusinessException(ErrorCode.E10001, "计划已归档，不能修改自定义字段");
        }
    }

    /** 同一命名空间查重：公式列（FORMULA 行）+ 手工字段（四类手工行）都要看。 */
    private void requireKeyNotTaken(long planId, String key) {
        boolean takenByFormula = formulaColumnRepository.findFormulaColumns(planId).stream()
            .anyMatch(column -> key.equals(column.fieldKey()));
        if (takenByFormula) {
            throw new BusinessException(ErrorCode.E30505, "列键已被公式列占用：" + key);
        }
        if (repository.findByPlanAndKey(planId, key).isPresent()) {
            throw new BusinessException(ErrorCode.E30505, "列键重复：" + key);
        }
    }

    /** 展示顺序追加到末尾；空表从 0 开始。 */
    private int nextSortNo(long planId) {
        return repository.listByPlan(planId).stream()
            .mapToInt(CustomField::sortNo).max().orElse(-1) + 1;
    }

    /** 同计划中引用了 {@code fieldKey} 的公式列键（按配置顺序）。 */
    private List<String> referencingFormulaKeys(long planId, String fieldKey) {
        List<String> blockers = new ArrayList<>();
        for (FormulaColumn column : formulaColumnRepository.findFormulaColumns(planId)) {
            if (references(column, fieldKey)) {
                blockers.add(column.fieldKey());
            }
        }
        return blockers;
    }

    /**
     * 公式列是否引用了该字段。
     *
     * <p>存量表达式解析失败时退化为「文本里出现过这个键就算引用」：
     * 解析不了不放行删除，宁可让人先修好公式列配置（{@code E30502}），
     * 也不能静默删掉一条仍写在表达式里的字段——那会让公式变成 {@code E30504} 的悬空引用。
     */
    private static boolean references(FormulaColumn column, String fieldKey) {
        String expr = column.formulaExpr();
        if (expr == null || expr.isBlank()) {
            return false;
        }
        try {
            return FormulaColumnGraph.referencedFields(FormulaParser.parse(expr)).contains(fieldKey);
        } catch (RuntimeException e) {
            return expr.contains(fieldKey);
        }
    }
}
