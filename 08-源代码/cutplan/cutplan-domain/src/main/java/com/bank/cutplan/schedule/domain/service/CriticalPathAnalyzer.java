package com.bank.cutplan.schedule.domain.service;

import com.bank.cutplan.schedule.domain.model.CriticalPathResult;
import com.bank.cutplan.schedule.domain.model.CriticalPathResult.TaskFloat;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 关键路径逆推（需求 V2.0 · 4.13.1 / F-4.13.1）。
 *
 * <p>在正推结果（ES/EF，即各任务当前计划时间）上做 CPM 逆推：按拓扑逆序求
 * LS/LF，总时差 TF = LS − ES（按工作日分钟，取 LS−ES 与 LF−EF 中更紧者）。
 * TF=0 为关键任务，TF&lt;0 单列为「不可行」，不与关键路径混标。
 *
 * <p>三条口径（需求明确，改动会让标记整体失真）：
 * <ul>
 *   <li><b>时差按工作日计</b>：用任务自身的日历统计工作分钟，不用自然分钟相减——
 *       否则跨周末的关键任务会被算成有几十分钟到几千分钟时差，标红消失；</li>
 *   <li><b>锁定任务参与</b>：锁定只固定它的时间（ES/EF 就是锁定值），不改变依赖关系；
 *       锁定值晚于后继要求时自然算出负时差，落进「不可行」；</li>
 *   <li><b>没有后继的任务</b>（或后继未排期）以全图最晚完工作为 LF，即项目总完工时间。</li>
 * </ul>
 *
 * <p>非活动任务（4.23）不参与：按零工期节点（ES=原开始、EF=ES）留在逆推链路里传递
 * 「后继的最晚完成」约束，但<b>不进结果、不标关键/不可行、也不把项目总完工作推晚</b>。
 * 留在链路里是必需的：A → I（停用）→ B 时，若把 I 整个抽走，A 的 LF 会直接掉到
 * 项目总完工，把 A 误判为非关键。
 *
 * <p>本类同样不改 {@link Task}：结果只读，落库属应用层（S-03）。
 */
public final class CriticalPathAnalyzer {

    private final WorkingTimeCalculator clock;

    public CriticalPathAnalyzer(WorkingTimeCalculator clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** 24×7 基准（无日历环境与算法基准）。 */
    public static CriticalPathAnalyzer continuous() {
        return new CriticalPathAnalyzer(WorkingTimeCalculator.continuous());
    }

    /**
     * 逆推全图的总时差。
     *
     * @param order      全图拓扑序（正序用于收集，逆序用于逆推）
     * @param graph      依赖图
     * @param tasksByPk  计划内任务；未排期（无 planTime）或不存在的节点不参与分析
     * @param deps       全部依赖（取 lag 用）
     */
    public CriticalPathResult analyze(TopoSort.TopoOrder order, DependencyGraph graph,
                                      Map<Long, Task> tasksByPk, List<Dependency> deps) {
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(tasksByPk, "tasksByPk");
        Objects.requireNonNull(deps, "deps");

        Map<Long, Map<Long, Integer>> lags = groupLags(deps);

        Map<Long, State> states = new HashMap<>();
        List<Long> topoPks = new ArrayList<>();
        Instant projectFinish = collectStates(order, graph, tasksByPk, states, topoPks);
        if (states.isEmpty() || projectFinish == null) {
            return CriticalPathResult.empty();
        }

        Map<Long, TaskFloat> result = new LinkedHashMap<>();
        List<Long> critical = new ArrayList<>();
        List<Long> infeasible = new ArrayList<>();
        for (int pos = topoPks.size() - 1; pos >= 0; pos--) {
            long pk = topoPks.get(pos);
            State state = states.get(pk);

            // 后继的最晚开始 − lag 就是本任务的最晚完成；无后继时以项目总完工封顶
            Instant lateFinish = projectFinish;
            for (Long succPk : graph.successorsOf(pk)) {
                State succ = states.get(succPk);
                if (succ == null) {
                    continue;
                }
                int lag = lags.getOrDefault(pk, Map.of()).getOrDefault(succPk, 0);
                Instant candidate = succ.lateStart.minus(Duration.ofMinutes(lag));
                if (candidate.isBefore(lateFinish)) {
                    lateFinish = candidate;
                }
            }
            Duration own = state.task.active() ? durationOf(state.task) : Duration.ZERO;
            state.lateStart = clock.subtractWorking(lateFinish, own, state.task.calendarId());
            // 非活动任务只做传递：晚时间已算出（供其前置取用），不进结果
            if (!state.task.active()) {
                continue;
            }

            long floatByStart = signedWorking(state, state.earlyStart, state.lateStart);
            long floatByFinish = signedWorking(state, state.earlyFinish, lateFinish);
            long totalFloat = Math.min(floatByStart, floatByFinish);
            boolean isCritical = totalFloat == 0;
            boolean isInfeasible = totalFloat < 0;

            TaskFloat item = new TaskFloat(pk, totalFloat, isCritical, isInfeasible,
                state.earlyStart, state.earlyFinish, state.lateStart, lateFinish);
            result.put(pk, item);
            if (isCritical) {
                critical.add(pk);
            } else if (isInfeasible) {
                infeasible.add(pk);
            }
        }
        // 逆序算完再按拓扑序重排，报表与快照比对才稳定
        Map<Long, TaskFloat> ordered = new LinkedHashMap<>();
        for (Long pk : topoPks) {
            TaskFloat item = result.get(pk);
            if (item != null) {
                ordered.put(pk, item);
            }
        }
        List<Long> criticalOrdered = critical.stream().sorted(
            java.util.Comparator.comparingInt(topoPks::indexOf)).toList();
        List<Long> infeasibleOrdered = infeasible.stream().sorted(
            java.util.Comparator.comparingInt(topoPks::indexOf)).toList();
        return new CriticalPathResult(ordered, criticalOrdered, infeasibleOrdered);
    }

    /**
     * 收集账与逆推要用的节点状态，返回项目总完工（{@code null} 表示全图没有活动任务）。
     *
     * <p>非活动任务按零工期节点：早完成 = 早开始（原位置）；它不参与项目总完工的取值。
     */
    private static Instant collectStates(TopoSort.TopoOrder order, DependencyGraph graph,
                                        Map<Long, Task> tasksByPk, Map<Long, State> states,
                                        List<Long> topoPks) {
        Instant projectFinish = null;
        for (int pos = 0; pos < order.size(); pos++) {
            long pk = graph.pkAt(order.indexAt(pos));
            Task task = tasksByPk.get(pk);
            if (task == null || task.planTime() == null) {
                continue;
            }
            TimeRange range = task.planTime();
            Instant earlyFinish = task.active() ? range.finish() : range.start();
            states.put(pk, new State(task, range.start(), earlyFinish));
            topoPks.add(pk);
            if (task.active()
                && (projectFinish == null || earlyFinish.isAfter(projectFinish))) {
                projectFinish = earlyFinish;
            }
        }
        return projectFinish;
    }

    /** 有向（可负）工作分钟差：to 早于 from 时取负。 */
    private long signedWorking(State state, Instant from, Instant to) {
        if (to.isBefore(from)) {
            return -clock.workingMinutesBetween(to, from, state.task.calendarId());
        }
        return clock.workingMinutesBetween(from, to, state.task.calendarId());
    }

    private static Duration durationOf(Task task) {
        return Duration.ofMinutes(task.duration() == null ? 0 : task.duration().minutes());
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

    /** 逆推过程中的可变状态：早时间只读，晚时间待填。 */
    private static final class State {
        private final Task task;
        private final Instant earlyStart;
        private final Instant earlyFinish;
        private Instant lateStart;

        private State(Task task, Instant earlyStart, Instant earlyFinish) {
            this.task = task;
            this.earlyStart = earlyStart;
            this.earlyFinish = earlyFinish;
        }
    }
}
