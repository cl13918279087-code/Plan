package com.bank.cutplan.application.meta;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.meta.domain.model.CustomField;
import com.bank.cutplan.meta.domain.model.CustomFieldType;
import com.bank.cutplan.meta.domain.model.CustomFieldValidation;
import com.bank.cutplan.meta.domain.repository.CustomFieldRepository;
import com.bank.cutplan.meta.domain.repository.TaskCustomValueRepository;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditEntry;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 切片 S-18c2：任务级自定义字段取值的校验/合并/审计（4.19.3）。
 *
 * <p>钉的都是「不拦就静默脏数据」的分支：非法值入库、未知键变孤儿值、
 * 跨计划把值挂到别人的任务上、无变化也刷审计。
 */
class CustomFieldValueServiceTest {

    private static final long PLAN_ID = 512L;
    private static final long TASK_PK = 9001L;
    private static final long OPERATOR = 33L;

    private Map<Long, Map<String, Object>> values;
    private List<CustomField> fields;
    private List<AuditEntry> audits;
    private CustomFieldValueService service;

    @BeforeEach
    void setUp() {
        values = new LinkedHashMap<>();
        fields = new ArrayList<>();
        audits = new ArrayList<>();
        service = newService(PlanStatus.DRAFT, PLAN_ID, OPERATOR);
    }

    private CustomFieldValueService newService(PlanStatus status, long taskPlanId, long op) {
        Plan plan = Plan.create("P-V", "取值测试计划", "B-1",
            com.bank.cutplan.task.domain.model.TimeRange.of(Instant.now().minus(30, ChronoUnit.DAYS),
                Instant.now().plus(30, ChronoUnit.DAYS)), 1L);
        plan.restoreIdentity(PLAN_ID, status, 1L);
        PlanRepository planRepo = id -> id == PLAN_ID ? Optional.of(plan) : Optional.empty();
        return new CustomFieldValueService(valuesRepo(), fieldsRepo(), taskRepo(taskPlanId),
            planRepo, new MemoryAudit());
    }

    /** 内存审计：只记 write，读操作人不在本测试范围。 */
    private final class MemoryAudit implements AuditLogRepository {
        @Override
        public void write(AuditEntry entry) {
            audits.add(entry);
        }

        @Override
        public Optional<Long> latestOperator(Long planId, String targetType, String targetId,
                                             String field) {
            throw new UnsupportedOperationException("本测试不查操作人");
        }
    }

    private TaskCustomValueRepository valuesRepo() {
        return new TaskCustomValueRepository() {
            @Override
            public Map<String, Object> findByTask(long taskPk) {
                return new LinkedHashMap<>(values.getOrDefault(taskPk, Map.of()));
            }

            @Override
            public void save(long taskPk, long planId, Map<String, Object> incoming) {
                values.put(taskPk, new LinkedHashMap<>(incoming));
            }
        };
    }

    private CustomFieldRepository fieldsRepo() {
        return new CustomFieldRepository() {
            @Override
            public Optional<CustomField> findById(long id) {
                throw new UnsupportedOperationException("本测试不按主键查字段");
            }

            @Override
            public Optional<CustomField> findByPlanAndKey(long planId, String fieldKey) {
                return fields.stream().filter(f -> f.fieldKey().equals(fieldKey)).findFirst();
            }

            @Override
            public List<CustomField> listByPlan(long planId) {
                return List.copyOf(fields);
            }

            @Override
            public CustomField insert(CustomField field, long operatorId) {
                throw new UnsupportedOperationException("本测试只读定义");
            }

            @Override
            public int softDelete(long id, long operatorId) {
                throw new UnsupportedOperationException("本测试只读定义");
            }
        };
    }

    /** TaskRepository 方法太多（23 个），只实现服务用到的 findById，其余调用即失败。 */
    private static TaskRepository taskRepo(long taskPlanId) {
        Task task = Task.create(taskPlanId, TaskId.ofSequence(1), "取值任务", null,
            WbsCode.root(1), 1);
        task.restoreIdentity(TASK_PK, 0);
        return (TaskRepository) Proxy.newProxyInstance(TaskRepository.class.getClassLoader(),
            new Class<?>[] {TaskRepository.class}, (proxy, method, args) -> {
                if ("findById".equals(method.getName())) {
                    return args[0] != null && ((Long) args[0]) == TASK_PK
                        ? Optional.of(task) : Optional.empty();
                }
                throw new UnsupportedOperationException("本测试未用到：" + method.getName());
            });
    }

    private void define(String key, CustomFieldType type, CustomFieldValidation validation) {
        fields.add(new CustomField(1L, PLAN_ID, key, key, type, validation, fields.size()));
    }

    private static CustomFieldValidation optional() {
        return CustomFieldValidation.NONE;
    }

    @Test
    @DisplayName("校验失败报 E30506 并点名列键：不写库、不写审计")
    void invalidValueRejected() {
        define("score", CustomFieldType.NUMBER, optional());

        assertThatThrownBy(() -> service.save(PLAN_ID, TASK_PK, Map.of("score", "abc"), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30506)
            .extracting(e -> ((BusinessException) e).renderMessage())
            .asString().contains("score");
        assertThat(values).isEmpty();
        assertThat(audits).isEmpty();
    }

    @Test
    @DisplayName("未知列键报 E30508：静默收下会变成界面上没有的孤儿值")
    void unknownKeyRejected() {
        define("score", CustomFieldType.NUMBER, optional());

        assertThatThrownBy(() -> service.save(PLAN_ID, TASK_PK, Map.of("ghost", "1"), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30508)
            .extracting(e -> ((BusinessException) e).renderMessage())
            .asString().contains("ghost");
        assertThat(values).isEmpty();
    }

    @Test
    @DisplayName("跨计划任务报 E30222：不能把值挂到别的计划的任务上")
    void crossPlanTaskRejected() {
        define("score", CustomFieldType.NUMBER, optional());
        CustomFieldValueService other = newService(PlanStatus.DRAFT, PLAN_ID + 1, OPERATOR);

        assertThatThrownBy(() -> other.save(PLAN_ID, TASK_PK, Map.of("score", "1"), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30222);
        assertThat(values).isEmpty();
    }

    @Test
    @DisplayName("归档计划报 E10001（读不受限）")
    void archivedPlanRejected() {
        define("score", CustomFieldType.NUMBER, optional());
        CustomFieldValueService archived = newService(PlanStatus.ARCHIVED, PLAN_ID, OPERATOR);

        assertThatThrownBy(() -> archived.save(PLAN_ID, TASK_PK, Map.of("score", "1"), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10001);
    }

    @Test
    @DisplayName("归一化：NUMBER 存数值、DATE 存 yyyy-MM-dd、TEXT 去空白当清空")
    void valuesNormalized() {
        define("amount", CustomFieldType.NUMBER, optional());
        define("day", CustomFieldType.DATE, optional());
        define("note", CustomFieldType.TEXT, optional());

        Map<String, Object> saved = service.save(PLAN_ID, TASK_PK,
            Map.of("amount", "12.50", "day", "2026-12-27", "note", "   "), OPERATOR);

        assertThat(saved.get("amount")).isEqualTo(new BigDecimal("12.50"));
        assertThat(saved.get("day")).isEqualTo(LocalDate.of(2026, 12, 27));
        assertThat(saved).doesNotContainKey("note");
        assertThat(values.get(TASK_PK).get("amount")).isEqualTo(new BigDecimal("12.50"));
    }

    @Test
    @DisplayName("必填列传 null 报 E30506（非必填清空则删键）")
    void requiredNullRejectedAndOptionalCleared() {
        define("must", CustomFieldType.TEXT, new CustomFieldValidation(true, null, null, null,
            null, null, List.of()));
        define("opt", CustomFieldType.TEXT, optional());
        service.save(PLAN_ID, TASK_PK, Map.of("must", "x", "opt", "y"), OPERATOR);

        assertThatThrownBy(() -> service.save(PLAN_ID, TASK_PK,
            Map.of("must", ""), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30506);
        Map<String, Object> cleared = service.save(PLAN_ID, TASK_PK,
            java.util.Collections.singletonMap("opt", null), OPERATOR);
        assertThat(cleared).doesNotContainKey("opt");
        assertThat(cleared.get("must")).isEqualTo("x");
    }

    @Test
    @DisplayName("合并语义：未提交的键保持原值；审计只记变化的键")
    void mergeKeepsOtherKeysAndAuditsOnlyChanges() {
        define("a", CustomFieldType.TEXT, optional());
        define("b", CustomFieldType.TEXT, optional());
        values.put(TASK_PK, new LinkedHashMap<>(Map.of("a", "old-a", "b", "old-b")));

        Map<String, Object> saved = service.save(PLAN_ID, TASK_PK, Map.of("b", "new-b"), OPERATOR);

        assertThat(saved).containsEntry("a", "old-a").containsEntry("b", "new-b");
        assertThat(audits).hasSize(1);
        AuditEntry entry = audits.get(0);
        assertThat(entry.targetType()).isEqualTo("TASK_CUSTOM_VALUE");
        assertThat(entry.targetId()).isEqualTo(String.valueOf(TASK_PK));
        assertThat(entry.beforeData()).containsOnlyKeys("b").containsEntry("b", "old-b");
        assertThat(entry.afterData()).containsOnlyKeys("b").containsEntry("b", "new-b");
    }

    @Test
    @DisplayName("无变化不写库不写审计；无操作人不写审计")
    void noChangeAndNoOperator() {
        define("a", CustomFieldType.TEXT, optional());
        values.put(TASK_PK, new LinkedHashMap<>(Map.of("a", "same")));

        service.save(PLAN_ID, TASK_PK, Map.of("a", "same"), OPERATOR);
        assertThat(audits).isEmpty();

        service.save(PLAN_ID, TASK_PK, Map.of("a", "changed"), 0L);
        assertThat(values.get(TASK_PK)).containsEntry("a", "changed");
        assertThat(audits).isEmpty();
    }

    @Test
    @DisplayName("直接传 LocalDate 也归一化；请求体为 null 报 E30506；计划不存在报 E20002")
    void datePassthroughNullBodyAndMissingPlan() {
        define("day", CustomFieldType.DATE, optional());

        assertThat(service.save(PLAN_ID, TASK_PK, Map.of("day", LocalDate.of(2026, 12, 27)), OPERATOR))
            .containsEntry("day", LocalDate.of(2026, 12, 27));
        assertThatThrownBy(() -> service.save(PLAN_ID, TASK_PK, null, OPERATOR))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30506);
        assertThatThrownBy(() -> service.save(999L, TASK_PK, Map.of("day", "2026-12-27"), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E20002);
    }

    @Test
    @DisplayName("list：从未录入返回空表；任务不存在报 E30222")
    void listReadsEmptyWhenAbsent() {
        define("a", CustomFieldType.TEXT, optional());

        assertThat(service.list(PLAN_ID, TASK_PK)).isEmpty();
        assertThatThrownBy(() -> service.list(PLAN_ID, 4242L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30222);
    }
}