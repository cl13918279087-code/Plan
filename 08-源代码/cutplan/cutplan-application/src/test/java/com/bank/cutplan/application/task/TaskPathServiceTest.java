package com.bank.cutplan.application.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.model.TaskPath;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 切片 S-10：路径分析应用层取数、归属校验与「关键路径只算一次」。
 */
class TaskPathServiceTest {

    private static final long PLAN_ID = 1L;
    private static final long CAL_ID = 9L;
    private static final Instant START = Instant.parse("2027-01-04T01:00:00Z");
    private static final Instant T0 = Instant.parse("2027-01-04T02:00:00Z");

    private static Task task(long pk, long planId, Instant start, Instant finish) {
        Task t = Task.create(planId, TaskId.ofSequence(pk + 1), "T" + pk, null,
            WbsCode.root(1), 1);
        t.restoreIdentity(pk, 0);
        t.changeTime(TimeRange.of(start, finish), ChangeCause.MANUAL, true);
        return t;
    }

    private static Plan plan() {
        Plan p = Plan.create("P-1", "路径分析测试计划", "B-1",
            TimeRange.of(START, START.plusSeconds(86400 * 5)), CAL_ID);
        p.restoreIdentity(PLAN_ID, PlanStatus.DRAFT, 1L);
        return p;
    }

    private static TaskRepository taskRepo(List<Task> tasks) {
        return (TaskRepository) Proxy.newProxyInstance(
            TaskRepository.class.getClassLoader(), new Class<?>[] {TaskRepository.class},
            (proxy, m, args) -> switch (m.getName()) {
                case "findById" -> tasks.stream()
                    .filter(t -> ((Number) args[0]).longValue() == t.id()).findFirst();
                case "findByPlan" -> tasks;
                default -> throw new UnsupportedOperationException(m.getName());
            });
    }

    private static DependencyRepository depRepo(List<Dependency> deps) {
        return (DependencyRepository) Proxy.newProxyInstance(
            DependencyRepository.class.getClassLoader(),
            new Class<?>[] {DependencyRepository.class},
            (proxy, m, args) -> {
                if ("findByPlan".equals(m.getName())) {
                    return deps;
                }
                throw new UnsupportedOperationException(m.getName());
            });
    }

    private static PlanRepository planRepo(Optional<Plan> plan) {
        return id -> Long.valueOf(PLAN_ID).equals(id) ? plan : Optional.empty();
    }

    private static PlanCalendarRepository calendarRepo() {
        return (PlanCalendarRepository) Proxy.newProxyInstance(
            PlanCalendarRepository.class.getClassLoader(),
            new Class<?>[] {PlanCalendarRepository.class},
            (proxy, m, args) -> {
                if ("findByPlan".equals(m.getName())) {
                    return List.of();
                }
                if ("findById".equals(m.getName())) {
                    return Optional.<PlanCalendar>empty();
                }
                throw new UnsupportedOperationException(m.getName());
            });
    }

    private static TaskPathService service(List<Task> tasks, List<Dependency> deps,
                                           Optional<Plan> plan) {
        return new TaskPathService(taskRepo(tasks), planRepo(plan), depRepo(deps), calendarRepo());
    }

    @Test
    @DisplayName("入参为空报 E30222；计划不存在报 E20002，不静默返回空链路")
    void nullArgsAndMissingPlanRejected() {
        TaskPathService svc = service(List.of(), List.of(), Optional.empty());

        assertThatThrownBy(() -> svc.path(null, 1L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30222);
        assertThatThrownBy(() -> svc.path(PLAN_ID, 1L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E20002);
    }

    @Test
    @DisplayName("任务属于别的计划：报 E30222，不能被当成无上下游返回空链路")
    void taskFromAnotherPlanIsRejected() {
        Task foreign = task(5L, 2L, T0, T0.plusSeconds(3600));
        TaskPathService svc = service(List.of(foreign, task(6L, PLAN_ID, T0, T0.plusSeconds(3600))),
            List.of(), Optional.of(plan()));

        assertThatThrownBy(() -> svc.path(PLAN_ID, 5L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30222);
    }

    @Test
    @DisplayName("链路与驱动路径来自同一次取数的关键路径：1→2→3 全关键，链按拓扑序")
    void chainAndDrivingPathAligned() {
        Task t1 = task(1L, PLAN_ID, T0, T0.plusSeconds(3600));
        Task t2 = task(2L, PLAN_ID, T0.plusSeconds(3600), T0.plusSeconds(7200));
        Task t3 = task(3L, PLAN_ID, T0.plusSeconds(7200), T0.plusSeconds(10800));
        List<Dependency> deps = List.of(Dependency.create(PLAN_ID, 1L, 2L, DepType.FS, 0),
            Dependency.create(PLAN_ID, 2L, 3L, DepType.FS, 0));
        TaskPathService svc = service(List.of(t3, t1, t2), deps, Optional.of(plan()));

        TaskPath p = svc.path(PLAN_ID, 2L);

        assertThat(p.ancestors()).containsExactly(1L);
        assertThat(p.descendants()).containsExactly(3L);
        assertThat(p.chain()).containsExactly(1L, 2L, 3L);
        assertThat(p.drivingPath()).containsExactly(1L, 2L, 3L);
        assertThat(p.critical()).isTrue();
        assertThat(p.totalFloatMinutes()).isZero();
    }
}
