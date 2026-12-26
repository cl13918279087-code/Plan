package com.bank.cutplan.application.gantt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryDependencyRepository;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 甘特视窗取数（A-14）。
 *
 * <p>要守住三件事：视窗裁剪按「有交集」而不是「完全在内」（跨边界的任务
 * 恰恰是用户最想看的）、分页不重不漏、依赖只回两端都在本页的。
 */
class GanttQueryServiceTest {

    private static final Long PLAN_ID = 1L;
    private static final Instant WINDOW_START = Instant.parse("2026-12-20T00:00:00Z");
    private static final Instant WINDOW_END = Instant.parse("2026-12-21T00:00:00Z");

    private InMemoryTaskRepository taskRepo;
    private InMemoryDependencyRepository depRepo;
    private GanttQueryService service;

    @BeforeEach
    void setUp() {
        taskRepo = new InMemoryTaskRepository();
        depRepo = new InMemoryDependencyRepository();
        Plan plan = Plan.create("P-G", "甘特测试计划", "B-1",
            TimeRange.of(WINDOW_START, WINDOW_END.plusSeconds(86400 * 3)), 1L);
        plan.restoreIdentity(PLAN_ID, PlanStatus.DRAFT, 1L);
        PlanRepository planRepo = id -> PLAN_ID.equals(id) ? Optional.of(plan) : Optional.empty();
        service = new GanttQueryService(taskRepo, depRepo, planRepo);
    }

    @Test
    @DisplayName("视窗取数：只回与视窗有交集的任务")
    void onlyOverlappingTasks() {
        taskRepo.save(task(1L, "2026-12-19T22:00:00Z", "2026-12-19T23:00:00Z"));
        taskRepo.save(task(2L, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z"));
        taskRepo.save(task(3L, "2026-12-21T22:00:00Z", "2026-12-21T23:00:00Z"));

        GanttWindow window = service.load(PLAN_ID, WINDOW_START, WINDOW_END, 1, 100);

        assertThat(window.tasks()).hasSize(1);
        assertThat(window.tasks().get(0).taskPk()).isEqualTo(2L);
        assertThat(window.total()).isEqualTo(1);
    }

    @Test
    @DisplayName("跨边界的任务要算在内：它正是用户最想看到的那条")
    void boundaryTasksAreIncluded() {
        // 开始在视窗前、结束在视窗内
        taskRepo.save(task(1L, "2026-12-19T23:00:00Z", "2026-12-20T01:00:00Z"));
        // 开始在视窗内、结束在视窗后
        taskRepo.save(task(2L, "2026-12-20T23:00:00Z", "2026-12-21T01:00:00Z"));

        GanttWindow window = service.load(PLAN_ID, WINDOW_START, WINDOW_END, 1, 100);

        assertThat(window.tasks()).hasSize(2);
    }

    @Test
    @DisplayName("分页：page/size 切片不重不漏")
    void paginationCoversAll() {
        for (long i = 1; i <= 5; i++) {
            taskRepo.save(task(i, "2026-12-20T0" + i + ":00:00Z", "2026-12-20T0" + i + ":30:00Z"));
        }

        GanttWindow first = service.load(PLAN_ID, WINDOW_START, WINDOW_END, 1, 2);
        GanttWindow second = service.load(PLAN_ID, WINDOW_START, WINDOW_END, 2, 2);
        GanttWindow third = service.load(PLAN_ID, WINDOW_START, WINDOW_END, 3, 2);

        assertThat(first.total()).isEqualTo(5);
        assertThat(first.tasks()).hasSize(2);
        assertThat(second.tasks()).hasSize(2);
        assertThat(third.tasks()).hasSize(1);
        // 三页拼起来正好 5 条，且不重复
        long distinct = java.util.stream.Stream.of(first, second, third)
            .flatMap(w -> w.tasks().stream())
            .map(GanttWindow.GanttTask::taskPk)
            .distinct()
            .count();
        assertThat(distinct).isEqualTo(5);
    }

    @Test
    @DisplayName("依赖：只回两端都在本页的依赖")
    void dependenciesAreFilteredByPage() {
        taskRepo.save(task(1L, "2026-12-20T01:00:00Z", "2026-12-20T02:00:00Z"));
        taskRepo.save(task(2L, "2026-12-20T03:00:00Z", "2026-12-20T04:00:00Z"));
        taskRepo.save(task(3L, "2026-12-20T05:00:00Z", "2026-12-20T06:00:00Z"));
        depRepo.seed(1L, PLAN_ID, 1L, 2L, 0);
        depRepo.seed(2L, PLAN_ID, 2L, 3L, 0);

        GanttWindow window = service.load(PLAN_ID, WINDOW_START, WINDOW_END, 1, 100);

        assertThat(window.dependencies()).hasSize(2);
    }

    @Test
    @DisplayName("视窗边界反了：直接拒绝，不返回一个空窗口")
    void invertedWindowIsRejected() {
        assertThatThrownBy(() -> service.load(PLAN_ID, WINDOW_END, WINDOW_START, 1, 100))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("单页条数有上限：不让前端一个 size 把库拖垮")
    void pageSizeIsCapped() {
        for (long i = 1; i <= 5; i++) {
            taskRepo.save(task(i, "2026-12-20T0" + i + ":00:00Z", "2026-12-20T0" + i + ":30:00Z"));
        }

        GanttWindow window = service.load(PLAN_ID, WINDOW_START, WINDOW_END, 1, 999999);

        assertThat(window.size()).isEqualTo(GanttQueryService.MAX_PAGE_SIZE);
    }

    @Test
    @DisplayName("计划不存在：报 E20002，不能拿空计划去查任务")
    void unknownPlanRejected() {
        GanttQueryService other = new GanttQueryService(taskRepo, depRepo, id -> Optional.empty());

        assertThatThrownBy(() -> other.load(PLAN_ID, WINDOW_START, WINDOW_END, 1, 100))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E20002);
    }

    @Test
    @DisplayName("脏数据：窗口仓储若返回无 planTime 的任务，甘特条出 null 而不是 NPE")
    void toleratesTaskWithoutPlanTime() {
        Task noTime = Task.create(PLAN_ID, TaskId.ofSequence(99), "无排期任务", null,
            WbsCode.root(1), 1);
        noTime.restoreIdentity(99L, 0);
        InMemoryTaskRepository lenient = new InMemoryTaskRepository() {
            @Override
            public List<Task> findByPlanWindow(Long planId, Instant ws, Instant we,
                                               int limit, int offset) {
                return List.of(noTime);
            }

            @Override
            public int countByPlanWindow(Long planId, Instant ws, Instant we) {
                return 1;
            }
        };
        GanttQueryService lenientService = new GanttQueryService(lenient, depRepo,
            id -> Optional.of(Plan.create("P-G", "甘特测试计划", "B-1",
                TimeRange.of(WINDOW_START, WINDOW_END.plusSeconds(86400 * 3)), 1L)));

        GanttWindow window = lenientService.load(PLAN_ID, WINDOW_START, WINDOW_END, 1, 100);

        assertThat(window.tasks()).hasSize(1);
        assertThat(window.tasks().get(0).planStart()).isNull();
        assertThat(window.tasks().get(0).planFinish()).isNull();
        assertThat(window.tasks().get(0).durationMinutes()).isZero();
    }

    @Test
    @DisplayName("S-05 关键标红：落库的 isCritical/时差原样回传，未计算的时差为 null 不当 0")
    void criticalFlagsAreReturnedAsStored() {
        taskRepo.save(task(1L, "2026-12-20T01:00:00Z", "2026-12-20T02:00:00Z"));
        taskRepo.save(task(2L, "2026-12-20T03:00:00Z", "2026-12-20T04:00:00Z"));
        taskRepo.save(task(3L, "2026-12-20T05:00:00Z", "2026-12-20T06:00:00Z"));
        taskRepo.updateDerivedBatch(List.of(
            new TaskRepository.DerivedUpdate(1L, true, 0),
            new TaskRepository.DerivedUpdate(2L, false, 120)), 1L);

        GanttWindow window = service.load(PLAN_ID, WINDOW_START, WINDOW_END, 1, 100);

        GanttWindow.GanttTask crit = window.tasks().get(0);
        assertThat(crit.taskPk()).isEqualTo(1L);
        assertThat(crit.isCritical()).isTrue();
        assertThat(crit.totalFloatMinutes()).isZero();
        GanttWindow.GanttTask nonCrit = window.tasks().get(1);
        assertThat(nonCrit.isCritical()).isFalse();
        assertThat(nonCrit.totalFloatMinutes()).isEqualTo(120);
        // 任务 3 从未算过派生：不能补成关键，也不能把时差写 0
        GanttWindow.GanttTask unknown = window.tasks().get(2);
        assertThat(unknown.isCritical()).isFalse();
        assertThat(unknown.totalFloatMinutes()).isNull();
    }

    @Test
    @DisplayName("active 透出：停用任务在甘特里仍出现在视窗，但 active=false（前端置灰/依赖虚线认它）")
    void inactiveTaskStaysInWindowWithActiveFalse() {
        Task inactive = task(1L, "2026-12-20T01:00:00Z", "2026-12-20T02:00:00Z");
        inactive.deactivate();
        taskRepo.save(inactive);
        taskRepo.save(task(2L, "2026-12-20T03:00:00Z", "2026-12-20T04:00:00Z"));

        GanttWindow window = service.load(PLAN_ID, WINDOW_START, WINDOW_END, 1, 100);

        assertThat(window.tasks()).hasSize(2);
        assertThat(window.tasks().get(0).active()).isFalse();
        assertThat(window.tasks().get(1).active()).isTrue();
    }

    @Test
    @DisplayName("S-05 负时差（不可行）：不当关键路径标红，分钟数原样带出")
    void negativeFloatIsNotCritical() {
        taskRepo.save(task(1L, "2026-12-20T01:00:00Z", "2026-12-20T02:00:00Z"));
        taskRepo.updateDerivedBatch(List.of(
            new TaskRepository.DerivedUpdate(1L, false, -30)), 1L);

        GanttWindow window = service.load(PLAN_ID, WINDOW_START, WINDOW_END, 1, 100);

        assertThat(window.tasks().get(0).isCritical()).isFalse();
        assertThat(window.tasks().get(0).totalFloatMinutes()).isEqualTo(-30);
    }

    @Test
    @DisplayName("S-05 关键连线：只有两端都在关键路径上的依赖才标红")
    void dependencyIsCriticalOnlyWhenBothEndpointsCritical() {
        taskRepo.save(task(1L, "2026-12-20T01:00:00Z", "2026-12-20T02:00:00Z"));
        taskRepo.save(task(2L, "2026-12-20T03:00:00Z", "2026-12-20T04:00:00Z"));
        taskRepo.save(task(3L, "2026-12-20T05:00:00Z", "2026-12-20T06:00:00Z"));
        depRepo.seed(1L, PLAN_ID, 1L, 2L, 0);
        depRepo.seed(2L, PLAN_ID, 2L, 3L, 0);
        taskRepo.updateDerivedBatch(List.of(
            new TaskRepository.DerivedUpdate(1L, true, 0),
            new TaskRepository.DerivedUpdate(2L, true, 0),
            new TaskRepository.DerivedUpdate(3L, false, 60)), 1L);

        GanttWindow window = service.load(PLAN_ID, WINDOW_START, WINDOW_END, 1, 100);

        assertThat(window.dependencies()).hasSize(2);
        assertThat(window.dependencies().get(0).isCritical()).isTrue();
        assertThat(window.dependencies().get(1).isCritical()).isFalse();
    }

    @Test
    @DisplayName("S-05 空视窗：页内无任务就不去查派生字段，也不得报错")
    void emptyPageSkipsDerivedLookup() {
        InMemoryTaskRepository strict = new InMemoryTaskRepository() {
            @Override
            public List<TaskRepository.ScheduleDerived> findScheduleDerived(List<Long> pks) {
                throw new AssertionError("空页不应查派生字段");
            }
        };
        GanttQueryService empty = new GanttQueryService(strict, depRepo,
            id -> Optional.of(Plan.create("P-G", "甘特测试计划", "B-1",
                TimeRange.of(WINDOW_START, WINDOW_END.plusSeconds(86400 * 3)), 1L)));

        GanttWindow window = empty.load(PLAN_ID, WINDOW_START, WINDOW_END, 1, 100);

        assertThat(window.tasks()).isEmpty();
        assertThat(window.total()).isZero();
    }

    private static Task task(long pk, String start, String finish) {
        Task task = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), "任务" + pk, null,
            WbsCode.root((int) pk), (int) pk);
        task.restoreIdentity(pk, 0);
        task.changeTime(TimeRange.of(Instant.parse(start), Instant.parse(finish)),
            ChangeCause.MANUAL, true);
        return task;
    }
}
