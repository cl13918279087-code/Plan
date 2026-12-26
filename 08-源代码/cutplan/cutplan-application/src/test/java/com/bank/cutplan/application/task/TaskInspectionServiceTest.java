package com.bank.cutplan.application.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.model.DeadlineWarning;
import com.bank.cutplan.schedule.domain.model.TaskInspection;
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
 * 切片 S-08b：任务检查器应用层取数与归属校验。
 *
 * <p>只钉会静默给错答案的分支：拿别的计划的 taskPk 来问会算出「项目起点决定」、
 * 未排期任务被填成项目起点、视图里的枚举名/提前量与领域结果不一致。
 */
class TaskInspectionServiceTest {

    private static final long PLAN_ID = 1L;
    private static final long CAL_ID = 9L;
    private static final Instant START = Instant.parse("2027-01-04T01:00:00Z");
    private static final Instant T0 = Instant.parse("2027-01-04T02:00:00Z");

    private static Task task(long pk, long planId, Instant start, Instant finish) {
        Task t = Task.create(planId, TaskId.ofSequence(pk + 1), "T" + pk, null,
            WbsCode.root(1), 1);
        t.restoreIdentity(pk, 0);
        if (start != null) {
            t.changeTime(TimeRange.of(start, finish), ChangeCause.MANUAL, true);
        }
        return t;
    }

    private static Plan plan() {
        Plan p = Plan.create("P-1", "检查器测试计划", "B-1",
            TimeRange.of(START, START.plusSeconds(86400 * 5)), CAL_ID);
        p.restoreIdentity(PLAN_ID, PlanStatus.DRAFT, 1L);
        return p;
    }

    private static TaskRepository taskRepo(List<Task> tasks, Long... lookups) {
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

    private static final com.bank.cutplan.shared.audit.AuditLogRepository NO_AUDIT =
        new com.bank.cutplan.shared.audit.AuditLogRepository() {
            @Override
            public void write(com.bank.cutplan.shared.audit.AuditEntry entry) {
                throw new UnsupportedOperationException("检查器只读审计");
            }

            @Override
            public java.util.Optional<Long> latestOperator(Long planId, String targetType,
                                                           String targetId, String field) {
                return java.util.Optional.empty();
            }
        };

    /** 只回答指定键的操作人，并记下每次查询参数，钉住「键/目标类型/计划号」没写错。 */
    private static final class KeyedAudit implements com.bank.cutplan.shared.audit.AuditLogRepository {

        private final java.util.Map<String, Long> byField;
        private final java.util.List<String> queries = new java.util.ArrayList<>();

        KeyedAudit(java.util.Map<String, Long> byField) {
            this.byField = byField;
        }

        @Override
        public void write(com.bank.cutplan.shared.audit.AuditEntry entry) {
            throw new UnsupportedOperationException("检查器只读审计");
        }

        @Override
        public java.util.Optional<Long> latestOperator(Long planId, String targetType,
                                                       String targetId, String field) {
            queries.add(planId + "/" + targetType + "/" + targetId + "/" + field);
            return java.util.Optional.ofNullable(byField.get(field));
        }
    }

    private static TaskInspectionService service(List<Task> tasks, List<Dependency> deps,
                                                 Optional<Plan> plan) {
        return new TaskInspectionService(taskRepo(tasks), planRepo(plan), depRepo(deps),
            calendarRepo(), NO_AUDIT);
    }

    @Test
    @DisplayName("任务不属于路径里的计划：报 E30222，不能拿 A 计划的数据解释 B 计划的任务")
    void taskFromAnotherPlanIsRejected() {
        Task foreign = task(5L, 2L, T0, T0.plusSeconds(3600));
        // 必须真的把任务放进仓储：否则抛的是「查不到任务」（第 59 行）而不是归属校验（第 61 行），
        // 用例会以错误的理由通过。
        TaskInspectionService svc = service(List.of(foreign), List.of(), Optional.of(plan()));

        assertThatThrownBy(() -> svc.inspect(PLAN_ID, 5L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30222);
        assertThat(foreign.planId()).isEqualTo(2L);
    }

    @Test
    @DisplayName("计划不存在报 E20002；任务不存在报 E30222；空路径参数不查出半截结果")
    void missingInputsAreRejected() {
        TaskInspectionService svc = service(List.of(), List.of(), Optional.empty());

        assertThatThrownBy(() -> svc.inspect(PLAN_ID, 5L))
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E20002);

        TaskInspectionService withPlan = service(List.of(), List.of(), Optional.of(plan()));
        assertThatThrownBy(() -> withPlan.inspect(PLAN_ID, 5L))
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30222);
        assertThatThrownBy(() -> withPlan.inspect(null, 5L))
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30222);
        assertThatThrownBy(() -> withPlan.inspect(PLAN_ID, null))
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30222);
    }

    @Test
    @DisplayName("前置驱动：视图因子名与提前量来自领域结果，归因是 PREDECESSOR")
    void predecessorDrivesAndViewMirrorsDomain() {
        Task pred = task(10L, PLAN_ID, T0, T0.plusSeconds(3600));
        Task succ = task(11L, PLAN_ID, T0.plusSeconds(7200), T0.plusSeconds(10800));
        Dependency dep = Dependency.create(PLAN_ID, 10L, 11L, DepType.FS, 0);
        TaskInspectionService svc = service(List.of(pred, succ), List.of(dep), Optional.of(plan()));

        TaskInspectionService.InspectionView view = svc.inspectView(PLAN_ID, 11L);

        assertThat(view.scheduled()).isTrue();
        assertThat(view.taskPk()).isEqualTo(11L);
        assertThat(view.dominantSource()).isEqualTo("PREDECESSOR");
        assertThat(view.totalDelayMinutes()).isEqualTo(180);
        assertThat(view.factors()).extracting(TaskInspectionService.FactorView::kind)
            .contains("DRIVEN_PREDECESSOR");
        TaskInspectionService.FactorView driven = view.factors().stream()
            .filter(f -> "DRIVEN_PREDECESSOR".equals(f.kind())).findFirst().orElseThrow();
        assertThat(driven.relatedTaskPk()).isEqualTo(10L);
        assertThat(driven.gainMinutes()).isEqualTo(120);
    }

    @Test
    @DisplayName("未排期任务：scheduled=false、时刻为 null、不编造项目起点因素")
    void unscheduledTaskHasNoFactors() {
        Task unscheduled = task(12L, PLAN_ID, null, null);
        TaskInspectionService svc = service(List.of(unscheduled), List.of(), Optional.of(plan()));

        TaskInspectionService.InspectionView view = svc.inspectView(PLAN_ID, 12L);

        assertThat(view.scheduled()).isFalse();
        assertThat(view.plannedStart()).isNull();
        assertThat(view.plannedFinish()).isNull();
        assertThat(view.dominantSource()).isNull();
        assertThat(view.factors()).isEmpty();
        assertThat(view.totalDelayMinutes()).isZero();
    }

    @Test
    @DisplayName("任务已从计划列表消失（并发删除）：检查仍用刚读到的任务，不降级成项目起点")
    void taskMissingFromPlanListStillInspected() {
        Task succ = task(13L, PLAN_ID, T0.plusSeconds(7200), T0.plusSeconds(10800));
        TaskInspectionService svc = service(List.of(succ), List.of(), Optional.of(plan()));

        TaskInspectionService.InspectionView view = svc.inspectView(PLAN_ID, 13L);

        assertThat(view.scheduled()).isTrue();
        assertThat(view.plannedStart()).isEqualTo(T0.plusSeconds(7200));
        assertThat(view.factors()).extracting(TaskInspectionService.FactorView::kind)
            .containsExactly("PROJECT_START");
    }

    @Test
    @DisplayName("操作人回填：约束与锁定各取各的人，查询键与目标类型不许写错，其余因素恒空")
    void operatorBackfilledPerFactorKind() {
        Task t = task(14L, PLAN_ID, T0.plusSeconds(7200), T0.plusSeconds(10800));
        t.changeConstraint(com.bank.cutplan.task.domain.model.ConstraintType.MSO,
            T0.plusSeconds(7200));
        t.lockTime(true);
        KeyedAudit audit = new KeyedAudit(java.util.Map.of("constraint", 2001L, "timeLocked", 2002L));
        TaskInspectionService svc = new TaskInspectionService(taskRepo(List.of(t)),
            planRepo(Optional.of(plan())), depRepo(List.of()), calendarRepo(), audit);

        TaskInspectionService.InspectionView view = svc.inspectView(PLAN_ID, 14L);

        java.util.Map<String, Long> opByKind = new java.util.HashMap<>();
        view.factors().forEach(f -> opByKind.put(f.kind(), f.operatorId()));
        assertThat(opByKind).containsEntry("MANUAL_CONSTRAINT", 2001L)
            .containsEntry("TIME_LOCK", 2002L);
        assertThat(view.factors()).filteredOn(f -> !"MANUAL_CONSTRAINT".equals(f.kind())
                && !"TIME_LOCK".equals(f.kind()))
            .allSatisfy(f -> assertThat(f.operatorId()).as(f.kind()).isNull());
        // 键与目标必须对得上审计写入侧的口径，否则查到的永远是 null（静默显示「无人」）
        assertThat(audit.queries).containsExactly(
            PLAN_ID + "/TASK/14/constraint", PLAN_ID + "/TASK/14/timeLocked");
    }

    @Test
    @DisplayName("键不串味：审计里只有约束记录时，时间锁因素不得借用约束操作人")
    void lockDoesNotBorrowConstraintOperator() {
        Task t = task(15L, PLAN_ID, T0.plusSeconds(7200), T0.plusSeconds(10800));
        t.changeConstraint(com.bank.cutplan.task.domain.model.ConstraintType.MSO,
            T0.plusSeconds(7200));
        t.lockTime(true);
        KeyedAudit audit = new KeyedAudit(java.util.Map.of("constraint", 2001L));
        TaskInspectionService svc = new TaskInspectionService(taskRepo(List.of(t)),
            planRepo(Optional.of(plan())), depRepo(List.of()), calendarRepo(), audit);

        TaskInspectionService.InspectionView view = svc.inspectView(PLAN_ID, 15L);

        java.util.Map<String, Long> opByKind = new java.util.HashMap<>();
        view.factors().forEach(f -> opByKind.put(f.kind(), f.operatorId()));
        assertThat(opByKind).containsEntry("MANUAL_CONSTRAINT", 2001L)
            .containsEntry("TIME_LOCK", null);
    }

    @Test
    @DisplayName("查不到就 null：不得回落成 0 号或项目负责人")
    void operatorNullWhenAuditEmpty() {
        Task t = task(16L, PLAN_ID, T0.plusSeconds(7200), T0.plusSeconds(10800));
        t.lockTime(true);
        TaskInspectionService svc = service(List.of(t), List.of(), Optional.of(plan()));

        TaskInspectionService.InspectionView view = svc.inspectView(PLAN_ID, 16L);

        assertThat(view.factors()).isNotEmpty()
            .allSatisfy(f -> assertThat(f.operatorId()).isNull());
    }

    @Test
    @DisplayName("视图转换：领域侧非工作日 LocalDate 转为 yyyy-MM-dd 字符串，且不可变")
    void factorViewConvertsNonWorkingDatesToIsoStrings() {
        TaskInspection.DriverFactor cal = new TaskInspection.DriverFactor(
            TaskInspection.FactorKind.CALENDAR_SHIFT, null, T0, 3780, 3780,
            List.of(java.time.LocalDate.of(2027, 1, 9), java.time.LocalDate.of(2027, 1, 10)),
            "顺延");

        TaskInspectionService.FactorView view = TaskInspectionService.FactorView.withOperator(cal, null);

        assertThat(view.nonWorkingDates()).containsExactly("2027-01-09", "2027-01-10");
        assertThat(view.kind()).isEqualTo("CALENDAR_SHIFT");
        assertThat(view.wallDelayMinutes()).isEqualTo(3780);
    }

    @Test
    @DisplayName("预警接入检查器视图：最早可完成晚于截止时给出带分钟差的三级预警")
    void deadlineWarningExposedInView() {
        Task t = task(17L, PLAN_ID, T0, T0.plusSeconds(3600));
        t.changeDeadline(T0.minusSeconds(3600));
        TaskInspectionService svc = service(List.of(t), List.of(), Optional.of(plan()));

        TaskInspectionService.InspectionView view = svc.inspectView(PLAN_ID, 17L);

        assertThat(view.deadlineWarnings()).extracting(DeadlineWarning::level)
            .contains(DeadlineWarning.Level.DEADLINE_EXCEEDED);
        DeadlineWarning exceeded = view.deadlineWarnings().stream()
            .filter(w -> w.level() == DeadlineWarning.Level.DEADLINE_EXCEEDED).findFirst().orElseThrow();
        // 东八区 11:00 完成、09:00 截止，差 120 分钟：文案不带数字或算错时差都算坏
        assertThat(exceeded.minutes()).isEqualTo(120L);
        assertThat(exceeded.message()).contains("11:00").contains("09:00").contains("120");
        assertThat(view.factors()).isNotEmpty();
    }

    @Test
    @DisplayName("视图兜底：7 参旧构造预警为空表，显式 null 归一为空表且不共享外部入参")
    void inspectionViewNormalizesWarnings() {
        TaskInspectionService.InspectionView legacy = new TaskInspectionService.InspectionView(
            20L, null, null, false, null, 0, null);
        TaskInspectionService.InspectionView nulls = new TaskInspectionService.InspectionView(
            21L, null, null, false, null, 0, List.of(), null);

        assertThat(legacy.deadlineWarnings()).isEmpty();
        assertThat(legacy.factors()).isEmpty();
        assertThat(nulls.deadlineWarnings()).isEmpty();
    }

    @Test
    @DisplayName("未设截止且未排期：不编造预警（无 EF 就不报超截止，也不报假时差）")
    void noWarningWhenUnscheduled() {
        Task unscheduled = task(18L, PLAN_ID, null, null);
        unscheduled.changeDeadline(T0);
        TaskInspectionService svc = service(List.of(unscheduled), List.of(), Optional.of(plan()));

        TaskInspectionService.InspectionView view = svc.inspectView(PLAN_ID, 18L);

        assertThat(view.deadlineWarnings()).isEmpty();
    }

    @Test
    @DisplayName("未设截止日期：有时差耗尽预警也不会凭空报超截止")
    void noDeadlineWarningWithoutDeadline() {
        Task t = task(19L, PLAN_ID, T0, T0.plusSeconds(3600));
        TaskInspectionService svc = service(List.of(t), List.of(), Optional.of(plan()));

        TaskInspectionService.InspectionView view = svc.inspectView(PLAN_ID, 19L);

        assertThat(view.deadlineWarnings()).extracting(DeadlineWarning::level)
            .doesNotContain(DeadlineWarning.Level.DEADLINE_EXCEEDED);
    }
}
