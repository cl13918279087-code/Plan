package com.bank.cutplan.application.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.query.TaskQueryCriteria;
import com.bank.cutplan.task.domain.query.TaskQueryPort;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 任务列表分页查询（S-06b）。
 *
 * <p>锁三件会静默出错的事：
 * ① 总数取自 countPage 而不是本页条数（页面不报错、分页器页数少一半）；
 * ② 只传筛选不传 size 时筛选照样生效（回落旧全量 list 会把筛选整段丢掉）；
 * ③ 不分页时 page/size 必须为 null（旧客户端字段语义不变）。
 */
@DisplayName("TaskPageQueryService")
class TaskPageQueryServiceTest {

    private static final Long PLAN_ID = 100L;
    private static final Instant T0 = Instant.parse("2026-12-20T00:00:00Z");

    private InMemoryTaskRepository taskRepo;
    private FakePlanRepository planRepo;
    private TaskQueryService queryService;
    private RecordingQueryPort port;
    private TaskPageQueryService service;

    @BeforeEach
    void setUp() {
        taskRepo = new InMemoryTaskRepository();
        planRepo = new FakePlanRepository(plan(PLAN_ID, PlanStatus.DRAFT));
        queryService = new TaskQueryService(taskRepo, planRepo);
        port = new RecordingQueryPort();
        service = new TaskPageQueryService(port, taskRepo, planRepo, queryService);
    }

    private static Plan plan(long id, PlanStatus status) {
        Plan p = Plan.create("P" + id, "计划" + id, "B001",
            com.bank.cutplan.task.domain.model.TimeRange.of(T0, T0.plusSeconds(86_400)), 1L);
        p.restoreIdentity(id, status, 0L);
        return p;
    }

    private Task task(String taskId, Long parentPk, String wbs, int sortNo) {
        Task t = Task.create(PLAN_ID, TaskId.of(taskId), "任务" + taskId, parentPk,
            WbsCode.of(wbs), sortNo);
        t.changeDuration(Duration.ofMinutes(60), DurationUnit.MINUTE);
        return t;
    }

    @Test
    @DisplayName("分页：total 取自 countPage（不是本页条数），回显页码与页大小")
    void totalComesFromCount() {
        Task a = task("000001", null, "1", 1);
        Task b = task("000002", null, "2", 2);
        taskRepo.save(a);
        taskRepo.save(b);
        taskRepo.save(task("000003", a.id(), "1.1", 1));
        port.rows = List.of(a, b);
        port.count = 11;

        TaskPageQueryService.TaskPage page = service.page(PLAN_ID,
            new TaskQueryCriteria(null, null, new TaskQueryCriteria.Page(2, 2)));

        assertThat(page.total()).isEqualTo(11);
        assertThat(page.items()).hasSize(2);
        assertThat(page.page()).isEqualTo(2);
        assertThat(page.size()).isEqualTo(2);
        // 分页行也要带 hasChildren：漏了前端不画展开箭头，父节点点不开
        assertThat(page.items().get(0).hasChildren()).isTrue();
        assertThat(page.items().get(1).hasChildren()).isFalse();
    }

    @Test
    @DisplayName("不分页：page/size 为 null，行序沿用端口返回（旧客户端只读 total/items）")
    void unpagedKeepsLegacyShape() {
        Task a = task("000001", null, "1", 1);
        taskRepo.save(a);
        port.rows = List.of(a);
        port.count = 1;

        TaskPageQueryService.TaskPage page = service.page(PLAN_ID, TaskQueryCriteria.unpaged());

        assertThat(page.page()).isNull();
        assertThat(page.size()).isNull();
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items()).extracting(TaskQueryService.TaskNode::taskId)
            .containsExactly("000001");
    }

    @Test
    @DisplayName("只传筛选不传 size：筛选条件必须原样交给端口，不得回落旧全量查询")
    void filtersApplyEvenWhenUnpaged() {
        TaskQueryCriteria criteria = new TaskQueryCriteria(
            TaskQueryCriteria.Filters.ofStatus(List.of("TODO")),
            List.of(new TaskQueryCriteria.SortSpec(TaskQueryCriteria.Field.START, true)),
            TaskQueryCriteria.Page.unpaged());

        service.page(PLAN_ID, criteria);

        assertThat(port.lastQuery).isNotNull();
        assertThat(port.lastQuery.filters().statuses()).containsExactly("TODO");
        assertThat(port.lastQuery.sort()).hasSize(1);
        assertThat(port.lastQuery.paged()).isFalse();
    }

    @Test
    @DisplayName("条件为 null：按不限、不分页查端口（不会 NPE）")
    void nullCriteriaTreatedAsUnpaged() {
        port.rows = List.of();
        port.count = 0;

        TaskPageQueryService.TaskPage page = service.page(PLAN_ID, null);

        assertThat(page.total()).isZero();
        assertThat(page.items()).isEmpty();
        assertThat(port.lastQuery).isNotNull();
        assertThat(port.lastQuery.filters().statuses()).isEmpty();
        assertThat(port.lastQuery.paged()).isFalse();
    }

    @Test
    @DisplayName("空结果页：不查 hasChildren，total 仍回真实总数")
    void emptyPageSkipsChildrenLookup() {
        port.rows = List.of();
        port.count = 7;

        TaskPageQueryService.TaskPage page = service.page(PLAN_ID,
            new TaskQueryCriteria(null, null, new TaskQueryCriteria.Page(9, 20)));

        assertThat(page.total()).isEqualTo(7);
        assertThat(page.items()).isEmpty();
        assertThat(page.page()).isEqualTo(9);
    }

    @Test
    @DisplayName("计划不存在：抛 E20002 且不查任务（否则空计划与不存在混成同一个 200）")
    void planNotFound() {
        TaskPageQueryService other = new TaskPageQueryService(port, taskRepo,
            new FakePlanRepository(plan(999L, PlanStatus.DRAFT)), queryService);

        assertThatThrownBy(() -> other.page(PLAN_ID, TaskQueryCriteria.unpaged()))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E20002);
        assertThat(port.calls).isZero();
    }

    @Test
    @DisplayName("计划主键为 null：抛 E20002（不落到 SQL 里报空指针）")
    void nullPlanId() {
        assertThatThrownBy(() -> service.page(null, TaskQueryCriteria.unpaged()))
            .isInstanceOf(BusinessException.class);
        assertThat(port.calls).isZero();
    }

    @Test
    @DisplayName("分组：groupBy 按白名单透传，筛选条件照旧生效（小计基数不能变成当前页）")
    void groupsPassThroughFilters() {
        TaskQueryCriteria q = new TaskQueryCriteria(
            TaskQueryCriteria.Filters.ofOwner(7L), null, new TaskQueryCriteria.Page(1, 5));

        java.util.List<com.bank.cutplan.task.domain.query.TaskGroup> out =
            service.groups(PLAN_ID, q, com.bank.cutplan.task.domain.query.TaskGroup.GroupBy.OWNER);

        assertThat(out).hasSize(1);
        assertThat(port.lastGroupBy)
            .isEqualTo(com.bank.cutplan.task.domain.query.TaskGroup.GroupBy.OWNER);
        assertThat(port.lastQuery).isEqualTo(q);
    }

    @Test
    @DisplayName("分组：groupBy 为 null 报 E10001，不静默当「不分组」返回空表")
    void groupsNullGroupBy() {
        assertThatThrownBy(() -> service.groups(PLAN_ID, TaskQueryCriteria.unpaged(), null))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10001);
        assertThat(port.calls).isZero();
    }

    @Test
    @DisplayName("分组：计划不存在报 E20002")
    void groupsPlanNotFound() {
        TaskPageQueryService other = new TaskPageQueryService(port, taskRepo,
            new FakePlanRepository(plan(999L, PlanStatus.DRAFT)), queryService);

        assertThatThrownBy(() -> other.groups(PLAN_ID, TaskQueryCriteria.unpaged(),
            com.bank.cutplan.task.domain.query.TaskGroup.GroupBy.STAGE))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E20002);
        assertThat(port.calls).isZero();
    }

    @Test
    @DisplayName("自定义字段分组：列键去空白后下推，不静默回落成不分组；超长/空列键 E10001 且不打库")
    void groupsByCustomField() {
        java.util.List<com.bank.cutplan.task.domain.query.TaskGroup> out =
            service.groupsByCustomField(PLAN_ID, TaskQueryCriteria.unpaged(), "  cf_region  ");

        assertThat(out).hasSize(1);
        assertThat(port.lastGroupBy)
            .isEqualTo(com.bank.cutplan.task.domain.query.TaskGroup.GroupBy.CUSTOM_FIELD);
        assertThat(port.lastFieldKey).as("列键首尾空白必须去掉，否则 SQL 取不到值").isEqualTo("cf_region");

        int before = port.calls;
        assertThatThrownBy(() -> service.groupsByCustomField(PLAN_ID, TaskQueryCriteria.unpaged(), "  "))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10001);
        assertThatThrownBy(() -> service.groupsByCustomField(PLAN_ID, TaskQueryCriteria.unpaged(), null))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10001);
        assertThatThrownBy(() -> service.groupsByCustomField(PLAN_ID, TaskQueryCriteria.unpaged(),
            "x".repeat(com.bank.cutplan.task.domain.query.TaskQueryCriteria.CustomFieldFilter
                .MAX_KEY_LENGTH + 1)))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10001);
        assertThat(port.calls).as("非法列键不能先打一次库").isEqualTo(before);
    }

    @Test
    @DisplayName("分组：CUSTOM_FIELD 不能走 groups（无固定列），否则 null 会被拼进 SQL")
    void groupsRejectsCustomFieldWithoutKey() {
        assertThatThrownBy(() -> service.groups(PLAN_ID, TaskQueryCriteria.unpaged(),
            com.bank.cutplan.task.domain.query.TaskGroup.GroupBy.CUSTOM_FIELD))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10001);
        assertThat(port.calls).isZero();
    }

    /** 记录型端口替身：记住最后一次条件与调用次数。 */
    private static final class RecordingQueryPort implements TaskQueryPort {

        private List<Task> rows = List.of();
        private int count;
        private TaskQueryCriteria lastQuery;
        private com.bank.cutplan.task.domain.query.TaskGroup.GroupBy lastGroupBy;
        private String lastFieldKey;
        private final List<com.bank.cutplan.task.domain.query.TaskGroup> groups = List.of(
            com.bank.cutplan.task.domain.query.TaskGroup.of(
                com.bank.cutplan.task.domain.query.TaskGroup.GroupBy.OWNER, "7", 2, 120, 180));
        private int calls;
        private final List<TaskQueryCriteria> seen = new ArrayList<>();

        @Override
        public List<Task> findPage(long planId, TaskQueryCriteria query) {
            lastQuery = query;
            seen.add(query);
            calls++;
            return rows;
        }

        @Override
        public int countPage(long planId, TaskQueryCriteria query) {
            calls++;
            return count;
        }

        @Override
        public List<com.bank.cutplan.task.domain.query.TaskGroup> groupBy(long planId,
                TaskQueryCriteria query,
                com.bank.cutplan.task.domain.query.TaskGroup.GroupBy groupBy) {
            lastQuery = query;
            lastGroupBy = groupBy;
            calls++;
            return groups;
        }

        @Override
        public List<com.bank.cutplan.task.domain.query.TaskGroup> groupByCustom(long planId,
                TaskQueryCriteria query, String fieldKey) {
            lastQuery = query;
            lastFieldKey = fieldKey;
            lastGroupBy = com.bank.cutplan.task.domain.query.TaskGroup.GroupBy.CUSTOM_FIELD;
            calls++;
            return groups;
        }
    }

    /** 只读计划仓储替身（与 TaskQueryServiceTest 同口径，独立一份避免跨测试耦合）。 */
    private static final class FakePlanRepository
        implements com.bank.cutplan.plan.domain.repository.PlanRepository {
        private final java.util.Map<Long, Plan> store = new java.util.HashMap<>();

        FakePlanRepository(Plan plan) {
            store.put(plan.id(), plan);
        }

        @Override
        public java.util.Optional<Plan> findById(Long planPk) {
            return java.util.Optional.ofNullable(store.get(planPk));
        }

        @Override
        public int bumpVersion(Long planPk, long operatorId) {
            return 0;
        }
    }
}
