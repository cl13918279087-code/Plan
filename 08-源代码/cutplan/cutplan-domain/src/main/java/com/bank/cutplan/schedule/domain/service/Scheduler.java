package com.bank.cutplan.schedule.domain.service;

import com.bank.cutplan.schedule.domain.model.ScheduleResult;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.ConflictType;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.ScheduleConflict;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.ScheduleWarning;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.TaskShift;
import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.TimeSource;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 正推计算（T-S2-05）。
 *
 * <p>按拓扑序遍历闭包内节点，逐个求「最早可开始时刻」（EST）：
 * {@code EST = max(每个前置的 finish + lag)}，一期只有 FS 与 AND 语义——
 * 「所有前置都完成才能开始」是割接现场唯一能解释清楚的规则（业务确认 2026-12-12）。
 *
 * <p>三个基准优先级从高到低：本次编辑的种子时间 > 锁定时间 > 前置推导 > 计划开始。
 * 闭包外的前置不去重算，直接读它当前的计划完成时间：它没被改动，
 * 重算它反而会让结果多出一批与本次编辑无关的变更项。
 *
 * <p>本类不改 {@link Task}：输出只是一份「算出来的时间」，预览、落库、
 * 生成变更集都属于应用层（T-S2-09/T-S2-10）。让计算顺手写库，预览就没法做了。
 */
public final class Scheduler {

    /** 负 lag 被压到「前置开始」时产生的告警编号（前端/日志可识别）。 */
    public static final String WARN_NEGATIVE_LAG_CLAMPED = "SCHEDULE_NEGATIVE_LAG_CLAMPED";

    /** 违反约束且不能自动修正时产生的告警编号（目前只有 FNLT 走这条）。 */
    public static final String WARN_CONSTRAINT_VIOLATED = "SCHEDULE_CONSTRAINT_VIOLATED";

    private final WorkingTimeCalculator clock;
    private final ConstraintPolicy constraints;

    public Scheduler(WorkingTimeCalculator clock, ConstraintPolicy constraints) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.constraints = Objects.requireNonNull(constraints, "constraints");
    }

    /** 24×7 日历 + 无约束，供无日历环境与算法基准使用。 */
    public static Scheduler continuous() {
        return new Scheduler(WorkingTimeCalculator.continuous(), ConstraintPolicy.none());
    }

    /**
     * 执行正推。
     *
     * @param order        全图拓扑序
     * @param graph        依赖图
     * @param tasksByPk    计划内全部任务（含闭包外，作为上游基准）
     * @param deps         全部依赖（取 lag 用）
     * @param seeds        本次变更种子；闭包 = 种子及其全部下游
     * @param projectStart 计划开始时刻，任何任务不得早于它
     */
    public ScheduleResult forwardPass(TopoSort.TopoOrder order,
                                      DependencyGraph graph,
                                      Map<Long, Task> tasksByPk,
                                      List<Dependency> deps,
                                      Collection<Long> seeds,
                                      Instant projectStart) {
        return forwardPass(order, graph, tasksByPk, deps, seeds, projectStart, List.of());
    }

    /**
     * 带「降级重算」名单的正推（需求 4.26 决策②-1：静默归一，前置优先）。
     *
     * <p>{@code degraded} 里的种子仍在 {@code seeds} 里（要进闭包，下游照样要级联），
     * 但不再享受「种子时间就是前提」的早退——按普通节点从前置推导。
     * 用它的前提是调用方已把该任务的人工标记退掉（{@code markScheduledTime}），
     * 否则它会在 MANUAL 分支被当成人工值钉住、并报出与前置的冲突。
     *
     * @param degraded 进闭包但按非种子推导的种子主键；必须是 {@code seeds} 的子集
     */
    public ScheduleResult forwardPass(TopoSort.TopoOrder order,
                                      DependencyGraph graph,
                                      Map<Long, Task> tasksByPk,
                                      List<Dependency> deps,
                                      Collection<Long> seeds,
                                      Instant projectStart,
                                      Collection<Long> degraded) {
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(tasksByPk, "tasksByPk");
        Objects.requireNonNull(deps, "deps");
        Objects.requireNonNull(projectStart, "projectStart");

        long beginNs = System.nanoTime();
        int n = graph.size();
        BitSet closure = graph.closure(seeds);
        long closureMs = (System.nanoTime() - beginNs) / 1_000_000;
        BitSet seedSet = seedIndexes(graph, seeds);
        if (degraded != null) {
            seedSet.andNot(seedIndexes(graph, degraded));
        }

        Pass pass = new Pass(graph, tasksByPk, groupLags(deps), projectStart, n);
        List<TaskShift> changes = new ArrayList<>();
        List<ScheduleConflict> conflicts = new ArrayList<>();
        List<ScheduleWarning> warnings = new ArrayList<>();

        long forwardBeginNs = System.nanoTime();
        for (int pos = 0; pos < order.size(); pos++) {
            int i = order.indexAt(pos);
            if (closure.get(i)) {
                visit(pass, i, seedSet.get(i), changes, conflicts, warnings);
            }
        }

        long costMs = (System.nanoTime() - forwardBeginNs) / 1_000_000;
        return new ScheduleResult(changes, conflicts, warnings, closure.cardinality(),
            closureMs, costMs);
    }

    /** 处理一个闭包内节点：种子/锁定保持原值，其余按前置推导。 */
    private void visit(Pass pass, int i, boolean isSeed,
                       List<TaskShift> changes, List<ScheduleConflict> conflicts,
                       List<ScheduleWarning> warnings) {
        Task task = pass.tasks.get(pass.graph.pkAt(i));
        if (task == null) {
            return;
        }
        // 非活动任务（需求 4.23 方案②）：不进正推——自身时间保持原位、不改一个字节，
        // 也不产生变更/冲突/告警；对后继按「零工期节点」参与推导（见 Pass.effectiveFinish）。
        if (!task.active()) {
            return;
        }
        TimeRange before = task.planTime();
        // 种子节点的时间是「用户刚改成的值」，它就是本次计算的前提，不能再推一遍；
        // 只有它下游才需要重算。推种子会把手改的时间直接抹掉。
        if (before != null && (isSeed || task.isTimeLocked())) {
            if (!isSeed) {
                checkLockedConflict(pass, i, task, conflicts);
            }
            return;
        }
        // 人工指定的时间「以此为准」（需求 4.26）：重算不得覆盖，只把与前置的冲突报出来。
        // 覆盖了就没人知道人工值去哪了；不报冲突则结果与依赖矛盾却一片安静。
        if (before != null && task.timeSource() == TimeSource.MANUAL) {
            checkManualConflict(pass, i, task, conflicts);
            return;
        }

        Pass.Earliest earliest = pass.earliestStart(i);
        Instant start = clock.alignStart(earliest.start(), task.calendarId());
        start = constraints.adjustStart(task, start);
        start = notBeforeProject(start, task.calendarId(), pass.projectStart);
        Instant finish = clock.addWorking(start, toJavaDuration(task), task.calendarId());

        pass.starts[i] = start;
        pass.finishes[i] = finish;

        TimeRange after = TimeRange.of(start, finish);
        if (before == null || !before.equals(after)) {
            changes.add(new TaskShift(pass.graph.pkAt(i), before, after));
        }
        if (earliest.clampedByNegativeLag()) {
            warnings.add(new ScheduleWarning(pass.graph.pkAt(i), WARN_NEGATIVE_LAG_CLAMPED,
                "负 lag 超过前置工期，开始时间被压到前置开始 " + start));
        }
        for (String detail : constraints.violations(task, after)) {
            warnings.add(new ScheduleWarning(pass.graph.pkAt(i), WARN_CONSTRAINT_VIOLATED, detail));
        }
        // MSO「必须开始于」把任务硬按到约束日：若该日早于前置要求，排出的开始早于前置完成
        // 却一片安静（需求 4.4.6 时序冲突、4.4.2 冲突应告警而非静默覆盖）→ 只告警不改排程
        if (task.constraintType() == ConstraintType.MSO) {
            Instant required = clock.alignStart(earliest.start(), task.calendarId());
            if (start.isBefore(required)) {
                warnings.add(new ScheduleWarning(pass.graph.pkAt(i), WARN_CONSTRAINT_VIOLATED,
                    "必须开始于约束把开始排到 " + start + "，早于前置要求的 " + required
                        + "（" + Duration.between(start, required).toMinutes() + " 分钟）"));
            }
        }
    }

    private Instant notBeforeProject(Instant start, Long calendarId, Instant projectStart) {
        return start.isBefore(projectStart) ? clock.alignStart(projectStart, calendarId) : start;
    }

    /** 锁定节点被上游要求的时间晚于锁定开始，记冲突但不改动。 */
    private static void checkLockedConflict(Pass pass, int i, Task task,
                                            List<ScheduleConflict> conflicts) {
        Instant required = pass.earliestStart(i).start();
        if (required.isAfter(task.planTime().start())) {
            conflicts.add(new ScheduleConflict(task.id(), ConflictType.CONSTRAINT_BROKEN,
                "任务时间锁定在 " + task.planTime().start() + "，但前置要求不早于 " + required));
        }
    }

    /** 人工指定时间早于前置要求：记冲突但不改动（E30413 走预览的 conflicts 通道）。 */
    private static void checkManualConflict(Pass pass, int i, Task task,
                                           List<ScheduleConflict> conflicts) {
        Instant required = pass.earliestStart(i).start();
        if (required.isAfter(task.planTime().start())) {
            conflicts.add(new ScheduleConflict(task.id(), ConflictType.CONSTRAINT_BROKEN,
                "任务时间为人工指定 " + task.planTime().start() + "，但前置要求不早于 " + required));
        }
    }

    /** 种子主键 → 图内索引位图。 */
    private static BitSet seedIndexes(DependencyGraph graph, Collection<Long> seeds) {
        BitSet bits = new BitSet(graph.size());
        for (Long seed : seeds) {
            int idx = graph.indexOf(seed);
            if (idx >= 0) {
                bits.set(idx);
            }
        }
        return bits;
    }

    private static Duration toJavaDuration(Task task) {
        long minutes = task.duration() == null ? 0 : task.duration().minutes();
        return Duration.ofMinutes(minutes);
    }

    /** 依赖按「前置 → 后继 → lag」建索引；同边重复由唯一约束在数据层拦住。 */
    private static Map<Long, Map<Long, Integer>> groupLags(List<Dependency> deps) {
        Map<Long, Map<Long, Integer>> out = new HashMap<>();
        for (Dependency d : deps) {
            out.computeIfAbsent(d.predecessorId(), k -> new HashMap<>())
                .put(d.successorId(), d.lagMinutes());
        }
        return out;
    }

    /** 一次正推的只读上下文 + 时间数组，避免把 8 个参数一路透传。 */
    private static final class Pass {

        private final DependencyGraph graph;
        private final Map<Long, Task> tasks;
        private final Map<Long, Map<Long, Integer>> lagByEdge;
        private final Instant projectStart;
        private final Instant[] starts;
        private final Instant[] finishes;

        private Pass(DependencyGraph graph, Map<Long, Task> tasks,
                     Map<Long, Map<Long, Integer>> lagByEdge, Instant projectStart, int n) {
            this.graph = graph;
            this.tasks = tasks;
            this.lagByEdge = lagByEdge;
            this.projectStart = projectStart;
            this.starts = new Instant[n];
            this.finishes = new Instant[n];
            for (int i = 0; i < n; i++) {
                Task t = tasks.get(graph.pkAt(i));
                if (t != null && t.planTime() != null) {
                    starts[i] = t.planTime().start();
                    finishes[i] = t.planTime().finish();
                }
            }
        }

        /** 最早开始及其推导过程中的降级标记。 */
        private record Earliest(Instant start, boolean clampedByNegativeLag) {
        }

        /**
         * 求由前置推导出的最早开始。
         *
         * <p>没有前置时以计划开始为基准；约束日期由 {@link ConstraintPolicy} 在之后处理，
         * 这里只保证不早于计划开始。
         */
        private Earliest earliestStart(int i) {
            Instant base = null;
            boolean clamped = false;
            for (int e = graph.inBegin(i); e < graph.inEnd(i); e++) {
                int p = graph.inSourceAt(e);
                int lag = lagByEdge.getOrDefault(graph.pkAt(p), Map.of())
                    .getOrDefault(graph.pkAt(i), 0);
                Instant candidate = candidateFrom(p, lag);
                if (isNegativeLagClamped(p, lag)) {
                    // 压到前置开始：保留前置的工时，只压缩等待窗口
                    candidate = starts[p];
                    clamped = true;
                }
                if (base == null || candidate.isAfter(base)) {
                    base = candidate;
                }
            }
            if (base == null) {
                base = projectStart;
            }
            return new Earliest(base.isBefore(projectStart) ? projectStart : base, clamped);
        }

        /**
         * 前置对后继的「完成基准」。非活动前置按零工期节点处理（需求 4.23 方案②）：
         * 完成基准取它的开始（即原位置），后继因此紧跟在它原来的开始时刻之后，
         * 而不是等它原本那段工期走完。
         */
        private Instant effectiveFinish(int p) {
            Task pred = tasks.get(graph.pkAt(p));
            if (pred != null && !pred.active() && starts[p] != null) {
                return starts[p];
            }
            return finishes[p];
        }

        /** 前置完成 + lag；上游还没有计划时间时视为「不构成推迟」。 */
        private Instant candidateFrom(int p, int lag) {
            Instant predFinish = effectiveFinish(p);
            predFinish = predFinish == null ? projectStart : predFinish;
            return lag >= 0
                ? predFinish.plus(Duration.ofMinutes(lag))
                : predFinish.minus(Duration.ofMinutes(-(long) lag));
        }

        /** 负 lag 不能把后继推到前置开始之前：那不是「提前」，是把前置的工作压没了。 */
        private boolean isNegativeLagClamped(int p, int lag) {
            if (lag >= 0 || starts[p] == null) {
                return false;
            }
            return candidateFrom(p, lag).isBefore(starts[p]);
        }
    }
}
