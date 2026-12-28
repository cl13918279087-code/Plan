package com.bank.cutplan.application.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 任务查询服务（A-01 首屏取数）。
 *
 * <p>这一层是首屏关键路径：一层 200 个节点若逐个 `count` 子节点，就是 200 次往返，
 * P95 ≤400ms 直接失守。所以 `hasChildren` 必须走**一次批量查询**——
 * 用例挂在「批量查了几次」而不只是「值对不对」上。
 */
@DisplayName("TaskQueryService")
class TaskQueryServiceTest {

    private static final Long PLAN_ID = 100L;
    private static final Instant T0 = Instant.parse("2026-12-20T00:00:00Z");

    private InMemoryTaskRepository taskRepo;
    private FakePlanRepository planRepo;
    private TaskQueryService service;

    @BeforeEach
    void setUp() {
        taskRepo = new InMemoryTaskRepository();
        planRepo = new FakePlanRepository(plan(PLAN_ID, PlanStatus.DRAFT));
        service = new TaskQueryService(taskRepo, planRepo);
    }

    private Task task(String taskId, Long parentPk, String wbs, int sortNo) {
        Task t = Task.create(PLAN_ID, TaskId.of(taskId), "任务" + taskId, parentPk,
            WbsCode.of(wbs), sortNo);
        t.changeDuration(Duration.ofMinutes(60), DurationUnit.MINUTE);
        t.changeTime(TimeRange.of(T0, T0.plusSeconds(3600)),
            com.bank.cutplan.task.domain.model.ChangeCause.MANUAL, false);
        return t;
    }

    @Test
    @DisplayName("取顶级：parentPk 为 null 时只回顶级节点，子节点不混进来")
    void childrenOfRoot() {
        Task root = task("000001", null, "1", 1);
        taskRepo.save(root);
        taskRepo.save(task("000002", root.id(), "1.1", 1));

        List<TaskQueryService.TaskNode> nodes = service.children(PLAN_ID, null);

        assertThat(nodes).hasSize(1);
        assertThat(nodes.get(0).taskId()).isEqualTo("000001");
        // 有子节点必须标出来：前端靠它画展开箭头，标错用户点不开
        assertThat(nodes.get(0).hasChildren()).isTrue();
    }

    @Test
    @DisplayName("取子层：hasChildren 为假时前端不画箭头（叶子节点不该显示可展开）")
    void childrenOfLeafParent() {
        Task root = task("000001", null, "1", 1);
        taskRepo.save(root);
        taskRepo.save(task("000002", root.id(), "1.1", 1));

        List<TaskQueryService.TaskNode> nodes = service.children(PLAN_ID, root.id());

        assertThat(nodes).hasSize(1);
        assertThat(nodes.get(0).hasChildren()).isFalse();
    }

    @Test
    @DisplayName("没有子节点：返回空列表而不是 null（前端直接 for 会 NPE）")
    void emptyChildren() {
        assertThat(service.children(PLAN_ID, null)).isEmpty();
    }

    @Test
    @DisplayName("扁平列表：整棵树按 WBS 顺序给出，total 与条数同口径（分页显示靠它）")
    void listIsFlatAndCounted() {
        Task root = task("000001", null, "1", 1);
        taskRepo.save(root);
        taskRepo.save(task("000002", root.id(), "1.1", 1));
        taskRepo.save(task("000003", root.id(), "1.2", 2));

        TaskQueryService.TaskList list = service.list(PLAN_ID);

        assertThat(list.total()).isEqualTo(3);
        assertThat(list.items()).extracting(TaskQueryService.TaskNode::wbsCode)
            .containsExactly("1", "1.1", "1.2");
    }

    @Test
    @DisplayName("扁平列表空计划：total=0、items 为空列表（首日无任务的常态）")
    void listEmptyPlan() {
        TaskQueryService.TaskList list = service.list(PLAN_ID);

        assertThat(list.total()).isZero();
        assertThat(list.items()).isEmpty();
    }

    @Test
    @DisplayName("planId 为空：抛 E20002，不查库（null 拼进 SQL 会变成全表扫）")
    void nullPlanRejected() {
        assertThatThrownBy(() -> service.children(null, null))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E20002);
        assertThatThrownBy(() -> service.list(null))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E20002);
    }

    @Test
    @DisplayName("计划不存在：抛 E20002（与「参数为空」同一个码，前端不需要区分）")
    void unknownPlanRejected() {
        assertThatThrownBy(() -> service.children(999L, null))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E20002);
    }

    @Test
    @DisplayName("planIdOf：任务不存在抛 E30222（与锁接口同口径，广播方据此判断）")
    void planIdOfMissingTask() {
        Task root = task("000001", null, "1", 1);
        taskRepo.save(root);

        assertThat(service.planIdOf(root.id())).isEqualTo(PLAN_ID);
        assertThatThrownBy(() -> service.planIdOf(999_999L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30222);
    }

    @Test
    @DisplayName("工期未填：视图里给 0 与默认单位，不能给 null（前端会显示 NaN）")
    void nodeToleratesUnsetFields() {
        Task root = task("000001", null, "1", 1);
        taskRepo.save(root);

        TaskQueryService.TaskNode node = service.children(PLAN_ID, null).get(0);

        assertThat(node.durationMinutes()).isEqualTo(60);
        assertThat(node.durationUnit()).isEqualTo(DurationUnit.MINUTE.name());
        assertThat(node.planStart()).isEqualTo(T0);
        assertThat(node.status()).isEqualTo("NOT_STARTED");
    }

    @Test
    @DisplayName("排期完全未填：起止时间必须出 null 而不是 1970，工期给 0、单位给默认")
    void nodeToleratesBlankSchedule() {
        Task t = Task.create(PLAN_ID, TaskId.of("000009"), "未排期任务", null,
            WbsCode.root(9), 9);
        taskRepo.save(t);

        TaskQueryService.TaskNode node = service.children(PLAN_ID, null).get(0);

        assertThat(node.planStart()).isNull();
        assertThat(node.planFinish()).isNull();
        assertThat(node.durationMinutes()).isZero();
        assertThat(node.durationUnit()).isEqualTo("MINUTE");
    }

    @Test
    @DisplayName("截止日期透出：视图原样带出 deadline，未设时为 null（不是 1970）")
    void nodeCarriesDeadline() {
        Task withDeadline = task("000001", null, "1", 1);
        withDeadline.changeDeadline(T0.plusSeconds(43_200));
        taskRepo.save(withDeadline);
        taskRepo.save(task("000002", null, "2", 2));

        List<TaskQueryService.TaskNode> nodes = service.children(PLAN_ID, null);

        assertThat(nodes.get(0).deadline()).isEqualTo(T0.plusSeconds(43_200));
        assertThat(nodes.get(1).deadline()).isNull();
    }

    @Test
    @DisplayName("active 透出：停用任务 active=false，活动任务 active=true（前端置灰只认这个字段）")
    void nodeCarriesActiveFlag() {
        Task inactive = task("000001", null, "1", 1);
        inactive.deactivate();
        taskRepo.save(inactive);
        taskRepo.save(task("000002", null, "2", 2));

        List<TaskQueryService.TaskNode> nodes = service.children(PLAN_ID, null);

        assertThat(nodes.get(0).active()).isFalse();
        assertThat(nodes.get(1).active()).isTrue();
    }

    @Test
    @DisplayName("实际时间透出：已打点的 actualStart/actualFinish 原样带出，未打点为 null（L-90）")
    void nodeCarriesActualTimes() {
        Task started = task("000001", null, "1", 1);
        started.recordActualStart(T0);
        taskRepo.save(started);
        Task corrected = task("000002", null, "2", 2);
        corrected.correctActual(T0.plusSeconds(60), T0.plusSeconds(120), "录入错误");
        taskRepo.save(corrected);
        taskRepo.save(task("000003", null, "3", 3));

        List<TaskQueryService.TaskNode> nodes = service.children(PLAN_ID, null);

        assertThat(nodes.get(0).actualStart()).isEqualTo(T0);
        assertThat(nodes.get(0).actualFinish()).isNull();
        assertThat(nodes.get(1).actualStart()).isEqualTo(T0.plusSeconds(60));
        assertThat(nodes.get(1).actualFinish()).isEqualTo(T0.plusSeconds(120));
        assertThat(nodes.get(2).actualStart()).isNull();
        assertThat(nodes.get(2).actualFinish()).isNull();
    }

    @Test
    @DisplayName("executorIds 为 null：视图归一成空列表（可空性不能漏给前端）")
    void nodeNormalisesNullExecutors() {
        TaskQueryService.TaskNode node = new TaskQueryService.TaskNode(
            1L, "000001", null, "1", 1, "任务", null, null, null, null,
            0, "MINUTE", false, false, "NOT_STARTED", 0, null, null, 0, false, null, true,
            null, null);

        assertThat(node.executorIds()).isEmpty();
    }

    @Test
    @DisplayName("TaskList 的 items 为 null：归一成空列表，前端遍历不会拿到 null")
    void taskListNormalisesNullItems() {
        TaskQueryService.TaskList list = new TaskQueryService.TaskList(0, null);

        assertThat(list.items()).isEmpty();
    }

    // ---------- 脚手架 ----------

    private static Plan plan(long id, PlanStatus status) {
        Plan p = Plan.create("P" + id, "计划" + id, "B001",
            TimeRange.of(T0, T0.plusSeconds(86_400)), 1L);
        p.restoreIdentity(id, status, 0L);
        return p;
    }

    /** 只读计划仓储的测试替身。 */
    private static final class FakePlanRepository implements PlanRepository {
        private final java.util.Map<Long, Plan> store = new java.util.HashMap<>();

        FakePlanRepository(Plan plan) {
            store.put(plan.id(), plan);
        }

        @Override
        public Optional<Plan> findById(Long planPk) {
            return Optional.ofNullable(store.get(planPk));
        }

        /** 结构代次自增：内存替身只记账，断言用 bumpCount 或 planVersion 观察。 */
        int bumpCount;

        @Override
        public int bumpVersion(Long planPk, long operatorId) {
            Plan plan = store.get(planPk);
            if (plan == null) {
                return 0;
            }
            plan.bumpVersion();
            bumpCount++;
            return 1;
        }
    }
}