package com.bank.cutplan.application.task;

import com.bank.cutplan.application.schedule.DerivedFieldRefresher;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.model.TaskInspection;
import com.bank.cutplan.schedule.domain.model.TaskInspection.DriverFactor;
import com.bank.cutplan.schedule.domain.model.TaskInspection.FactorKind;
import com.bank.cutplan.schedule.domain.service.ConstraintResolver;
import com.bank.cutplan.schedule.domain.service.DependencyGraph;
import com.bank.cutplan.schedule.domain.service.TaskInspector;
import com.bank.cutplan.schedule.domain.service.WorkingTimeCalculator;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 任务检查器查询入口（需求 V2.0 · 4.15.1~4.15.3，切片 S-08b）。
 *
 * <p>领域内核 {@link TaskInspector} 只算解释，取数、拼图与「任务是否属于该计划」的
 * 归属校验在这一层。取数口径与 {@link com.bank.cutplan.application.schedule.RescheduleService}
 * 一致（同时读整计划任务与依赖、同一个 {@code buildClock}），否则解释里的分钟数会与
 * 甘特上真实的日期对不上。
 *
 * <p>未排期任务照实返回空因素（不编造 0 时刻）；任务不存在或不属于路径里的计划一律
 * 报 E30222，与锁接口同口径，避免拿 A 计划的 taskPk 去问 B 计划时算出「项目起点决定」。
 */
public class TaskInspectionService {

    private final TaskRepository taskRepo;
    private final PlanRepository planRepo;
    private final DependencyRepository depRepo;
    private final PlanCalendarRepository calendarRepo;
    private final AuditLogRepository auditLog;

    public TaskInspectionService(TaskRepository taskRepo, PlanRepository planRepo,
                                 DependencyRepository depRepo, PlanCalendarRepository calendarRepo,
                                 AuditLogRepository auditLog) {
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
        this.planRepo = Objects.requireNonNull(planRepo, "planRepo");
        this.depRepo = Objects.requireNonNull(depRepo, "depRepo");
        this.calendarRepo = Objects.requireNonNull(calendarRepo, "calendarRepo");
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
    }

    /** 取某计划下某任务的检查结果；数据缺失按错误码拒绝，不静默返回空。 */
    public TaskInspection inspect(Long planId, Long taskPk) {
        if (planId == null || taskPk == null) {
            throw new BusinessException(ErrorCode.E30222);
        }
        Plan plan = planRepo.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        Task task = taskRepo.findById(taskPk)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30222));
        if (!planId.equals(task.planId())) {
            throw new BusinessException(ErrorCode.E30222);
        }
        Map<Long, Task> byPk = new LinkedHashMap<>();
        for (Task t : taskRepo.findByPlan(planId)) {
            byPk.put(t.id(), t);
        }
        // 刚读到的任务必须进表：任务列表被并发删除后 byPk 里会缺它，检查器就退化成「项目起点」。
        byPk.putIfAbsent(task.id(), task);
        List<Dependency> deps = depRepo.findByPlan(planId);
        WorkingTimeCalculator clock = DerivedFieldRefresher.buildClock(plan, calendarRepo);
        DependencyGraph graph = DependencyGraph.build(byPk.keySet(), deps);
        Instant projectStart = plan.cutoverWindow().start();
        return new TaskInspector(clock, new ConstraintResolver(clock))
            .inspect(task, graph, byPk, deps, projectStart);
    }

    /** 对外视图：与领域对象同形，但不把领域枚举的内部细节直接甩给前端。 */
    public InspectionView inspectView(Long planId, Long taskPk) {
        TaskInspection r = inspect(planId, taskPk);
        // 约束操作人 / 锁定人不在 sch_task 列里，从审计回溯（S-08e）；查不到就是 null，
        // 绝不能填 0 或项目负责人——那是编造「谁定的」。
        String targetId = String.valueOf(r.taskPk());
        Long constraintOperator = auditLog
            .latestOperator(planId, "TASK", targetId, "constraint").orElse(null);
        Long locker = auditLog
            .latestOperator(planId, "TASK", targetId, "timeLocked").orElse(null);
        List<FactorView> factors = r.factors().stream()
            .map(f -> FactorView.withOperator(f, operatorFor(f, constraintOperator, locker)))
            .toList();
        return new InspectionView(r.taskPk(), r.plannedStart(), r.plannedFinish(),
            r.scheduled(), r.dominantSource() == null ? null : r.dominantSource().name(),
            r.totalDelayMinutes(), factors);
    }

    /** 只有「人工约束」与「时间锁定」两类因素有操作人；其余因素的操作人恒为 null。 */
    private static Long operatorFor(DriverFactor f, Long constraintOperator, Long locker) {
        return switch (f.kind()) {
            case MANUAL_CONSTRAINT -> constraintOperator;
            case TIME_LOCK -> locker;
            default -> null;
        };
    }

    /** 单条驱动因素视图。{@code nonWorkingDates} 是 ISO 日期（yyyy-MM-dd）升序，非日历因素为空表。 */
    public record FactorView(String kind, Long relatedTaskPk, Instant at, long gainMinutes,
                             long wallDelayMinutes, List<String> nonWorkingDates, String detail,
                             Long operatorId) {

        public FactorView {
            nonWorkingDates = nonWorkingDates == null ? List.of() : List.copyOf(nonWorkingDates);
        }

        /** 无清单、无操作人的便捷构造（非日历、非约束/锁定因素）。 */
        public FactorView(String kind, Long relatedTaskPk, Instant at, long gainMinutes,
                          long wallDelayMinutes, String detail) {
            this(kind, relatedTaskPk, at, gainMinutes, wallDelayMinutes, List.of(), detail, null);
        }

        /** 有清单但操作人由调用方另行回填的便捷构造。 */
        public FactorView(String kind, Long relatedTaskPk, Instant at, long gainMinutes,
                          long wallDelayMinutes, List<String> nonWorkingDates, String detail) {
            this(kind, relatedTaskPk, at, gainMinutes, wallDelayMinutes, nonWorkingDates, detail,
                null);
        }

        static FactorView withOperator(DriverFactor f, Long operatorId) {
            return new FactorView(f.kind().name(), f.relatedTaskPk(), f.at(), f.gainMinutes(),
                f.wallDelayMinutes(),
                f.nonWorkingDates().stream().map(java.time.LocalDate::toString).toList(),
                f.detail(), operatorId);
        }
    }

    /** 检查结果视图。{@code scheduled=false} 时时刻为 null、因素为空。 */
    public record InspectionView(Long taskPk, Instant plannedStart, Instant plannedFinish,
                                 boolean scheduled, String dominantSource,
                                 long totalDelayMinutes, List<FactorView> factors) {

        public InspectionView {
            factors = factors == null ? List.of() : List.copyOf(factors);
        }
    }
}
