package com.bank.cutplan.application.meta;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.formula.domain.model.FormulaColumn;
import com.bank.cutplan.formula.domain.repository.FormulaColumnRepository;
import com.bank.cutplan.meta.domain.model.CustomField;
import com.bank.cutplan.meta.domain.model.CustomFieldType;
import com.bank.cutplan.meta.domain.model.CustomFieldValidation;
import com.bank.cutplan.meta.domain.repository.CustomFieldRepository;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Instant;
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
 * 切片 S-18c：自定义字段定义的命名空间查重与删除引用保护（4.19.2/4.19.4）。
 *
 * <p>这里钉的都是「单测看不见就变成 500 或静默脏数据」的分支：
 * 手工字段与公式列同键 → 撞唯一索引 500；被公式引用的字段被删掉 → 公式悬空；
 * 跨计划删字段 → 删了别人的列。
 */
class CustomFieldServiceTest {

    private static final long PLAN_ID = 512L;
    private static final long OTHER_PLAN = 513L;

    private InMemoryCustomFields repo;
    private StubFormulaColumns formulas;
    private CustomFieldService service;

    @BeforeEach
    void setUp() {
        repo = new InMemoryCustomFields();
        formulas = new StubFormulaColumns();
        service = new CustomFieldService(repo, planRepo(PLAN_ID, PlanStatus.DRAFT), formulas);
    }

    private static PlanRepository planRepo(long planId, PlanStatus status) {
        Plan plan = Plan.create("P-CF", "自定义字段测试计划", "B-1",
            TimeRange.of(Instant.now().minus(30, ChronoUnit.DAYS),
                Instant.now().plus(30, ChronoUnit.DAYS)), 1L);
        plan.restoreIdentity(planId, status, 1L);
        return id -> planId == id ? Optional.of(plan) : Optional.empty();
    }

    private static CustomFieldCommand command(String key, CustomFieldType type) {
        return new CustomFieldCommand(key, "标题-" + key, type, CustomFieldValidation.NONE);
    }

    private static FormulaColumn formula(String key, String expr) {
        return new FormulaColumn(null, PLAN_ID, key, "公式-" + key, expr, 0, 0, 1, null, null);
    }

    // ------------------------------------------------------------ 新建

    @Test
    @DisplayName("新建：列键与同计划公式列同名 → E30505 且不落库（否则撞唯一索引 500）")
    void rejectsKeyTakenByFormulaColumn() {
        formulas.columns = List.of(formula("amount", "{cost}*2"));

        assertThatThrownBy(() -> service.create(PLAN_ID, command("amount", CustomFieldType.NUMBER), 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30505);
        assertThatThrownBy(() -> service.create(PLAN_ID, command("amount", CustomFieldType.NUMBER), 9L))
            .extracting(e -> ((BusinessException) e).renderMessage()).asString().contains("amount");
        assertThat(repo.rows).isEmpty();
    }

    @Test
    @DisplayName("新建：列键与同计划手工字段重复 → E30505 且不落库")
    void rejectsDuplicateManualKey() {
        CustomField existing = new CustomField(1L, PLAN_ID, "owner", "负责人",
            CustomFieldType.TEXT, CustomFieldValidation.NONE, 0);
        repo.rows.put("owner", existing);

        assertThatThrownBy(() -> service.create(PLAN_ID, command("owner", CustomFieldType.TEXT), 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).renderMessage()).asString()
            .contains("列键重复");
        assertThat(repo.inserted).isZero();
    }

    @Test
    @DisplayName("新建：展示顺序追加到末尾（空表 0，已有两列 → 2）")
    void appendsSortNo() {
        assertThat(service.create(PLAN_ID, command("first", CustomFieldType.TEXT), 9L).sortNo())
            .isZero();
        service.create(PLAN_ID, command("second", CustomFieldType.TEXT), 9L);
        assertThat(service.create(PLAN_ID, command("third", CustomFieldType.DATE), 9L).sortNo())
            .isEqualTo(2);
    }

    @Test
    @DisplayName("新建：列键格式不符（大写/中文/空）→ E30505，不进入查重")
    void rejectsBadKeyFormat() {
        assertThatThrownBy(() -> service.create(PLAN_ID, command("Owner", CustomFieldType.TEXT), 9L))
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30505);
        assertThatThrownBy(() -> service.create(PLAN_ID, command(null, CustomFieldType.TEXT), 9L))
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30505);
        assertThat(repo.inserted).isZero();
    }

    // ------------------------------------------------------------ 删除引用保护

    @Test
    @DisplayName("删除：被公式列（嵌套表达式内）引用 → E30507 点名公式列，且不软删")
    void deleteBlockedByFormulaReference() {
        CustomField cost = new CustomField(11L, PLAN_ID, "cost", "费用",
            CustomFieldType.NUMBER, CustomFieldValidation.NONE, 0);
        repo.rows.put("cost", cost);
        formulas.columns = List.of(formula("amount", "({cost} + {other}) * 2"),
            formula("plain", "{qty} * 3"));

        assertThatThrownBy(() -> service.delete(PLAN_ID, 11L, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30507);
        assertThatThrownBy(() -> service.delete(PLAN_ID, 11L, 9L))
            .extracting(e -> ((BusinessException) e).renderMessage()).asString()
            .contains("amount").doesNotContain("plain");
        assertThat(repo.softDeleted).isEmpty();
    }

    @Test
    @DisplayName("删除：公式列只引用别的键 → 放行软删")
    void deleteAllowedWhenNoFormulaReferencesKey() {
        repo.rows.put("owner", new CustomField(12L, PLAN_ID, "owner", "负责人",
            CustomFieldType.TEXT, CustomFieldValidation.NONE, 0));
        formulas.columns = List.of(formula("amount", "{cost} * 2"));

        service.delete(PLAN_ID, 12L, 9L);
        assertThat(repo.softDeleted).containsExactly(12L);
    }

    @Test
    @DisplayName("删除：存量公式表达式解析不了 → 退化为文本包含判定，含该键仍拒删")
    void deleteBlockedWhenFormulaUnparsableButMentionsKey() {
        repo.rows.put("cost", new CustomField(13L, PLAN_ID, "cost", "费用",
            CustomFieldType.NUMBER, CustomFieldValidation.NONE, 0));
        formulas.columns = List.of(formula("broken", "{cost} + +"));

        assertThatThrownBy(() -> service.delete(PLAN_ID, 13L, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30507);
        assertThat(repo.softDeleted).isEmpty();
    }

    @Test
    @DisplayName("删除：解析不了且文本不含该键 → 不误拦")
    void deleteAllowedWhenFormulaUnparsableAndUnrelated() {
        repo.rows.put("note", new CustomField(14L, PLAN_ID, "note", "备注",
            CustomFieldType.TEXT, CustomFieldValidation.NONE, 0));
        formulas.columns = List.of(formula("broken", "{qty} + +"));

        service.delete(PLAN_ID, 14L, 9L);
        assertThat(repo.softDeleted).containsExactly(14L);
    }

    @Test
    @DisplayName("删除：字段属于别的计划 → E30508，不软删（跨计划误删）")
    void deleteRejectsFieldFromOtherPlan() {
        repo.rows.put("cost", new CustomField(15L, OTHER_PLAN, "cost", "费用",
            CustomFieldType.NUMBER, CustomFieldValidation.NONE, 0));

        assertThatThrownBy(() -> service.delete(PLAN_ID, 15L, 9L))
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30508);
        assertThat(repo.softDeleted).isEmpty();
    }

    @Test
    @DisplayName("删除：查到后被并发删掉（软删返回 0）→ E30508，不当成功")
    void deleteReportsConcurrentRemoval() {
        repo.rows.put("owner", new CustomField(16L, PLAN_ID, "owner", "负责人",
            CustomFieldType.TEXT, CustomFieldValidation.NONE, 0));
        repo.softDeleteReturnsZero = true;

        assertThatThrownBy(() -> service.delete(PLAN_ID, 16L, 9L))
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30508);
    }

    // ------------------------------------------------------------ 计划状态

    @Test
    @DisplayName("归档计划：查询返回 E10001（不能改自定义字段）")
    void archivedPlanRejected() {
        CustomFieldService archived = new CustomFieldService(repo,
            planRepo(PLAN_ID, PlanStatus.ARCHIVED), formulas);

        assertThatThrownBy(() -> archived.create(PLAN_ID, command("owner", CustomFieldType.TEXT), 9L))
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E10001);
        assertThatThrownBy(() -> archived.list(PLAN_ID))
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E10001);
    }

    @Test
    @DisplayName("计划不存在：列表/新建/删除一律 E20002")
    void unknownPlanRejected() {
        CustomFieldService orphan = new CustomFieldService(repo, planRepo(PLAN_ID, PlanStatus.DRAFT),
            formulas);

        assertThatThrownBy(() -> orphan.list(999L))
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E20002);
        assertThatThrownBy(() -> orphan.delete(999L, 1L, 9L))
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E20002);
    }

    // ------------------------------------------------------------ 内存仓储

    private static final class InMemoryCustomFields implements CustomFieldRepository {

        private final Map<String, CustomField> rows = new LinkedHashMap<>();
        private final List<Long> softDeleted = new ArrayList<>();
        private long nextId = 100L;
        private int inserted;
        private boolean softDeleteReturnsZero;

        @Override
        public Optional<CustomField> findById(long id) {
            return rows.values().stream().filter(f -> f.id() != null && f.id() == id).findFirst();
        }

        @Override
        public Optional<CustomField> findByPlanAndKey(long planId, String fieldKey) {
            CustomField field = rows.get(fieldKey);
            return field != null && field.planId() != null && field.planId() == planId
                ? Optional.of(field) : Optional.empty();
        }

        @Override
        public List<CustomField> listByPlan(long planId) {
            return rows.values().stream()
                .filter(f -> f.planId() != null && f.planId() == planId)
                .sorted((a, b) -> Integer.compare(a.sortNo(), b.sortNo())).toList();
        }

        @Override
        public CustomField insert(CustomField field, long operatorId) {
            inserted++;
            CustomField saved = new CustomField(nextId++, field.planId(), field.fieldKey(),
                field.fieldName(), field.fieldType(), field.validation(), field.sortNo());
            rows.put(saved.fieldKey(), saved);
            return saved;
        }

        @Override
        public int softDelete(long id, long operatorId) {
            if (softDeleteReturnsZero) {
                return 0;
            }
            softDeleted.add(id);
            rows.values().removeIf(f -> f.id() != null && f.id() == id);
            return 1;
        }
    }

    private static final class StubFormulaColumns implements FormulaColumnRepository {

        private List<FormulaColumn> columns = List.of();

        @Override
        public List<FormulaColumn> findFormulaColumns(long planId) {
            return columns;
        }

        @Override
        public List<FormulaColumn> replaceFormulaColumns(long planId, List<FormulaColumn> cols,
                                                         long operatorId) {
            throw new UnsupportedOperationException("S-18c 不写公式列");
        }
    }
}
