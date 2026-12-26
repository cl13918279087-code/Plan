package com.bank.cutplan.schedule.domain.service;

import com.bank.cutplan.schedule.domain.model.CriticalPathResult;
import com.bank.cutplan.schedule.domain.model.CriticalPathResult.TaskFloat;
import com.bank.cutplan.schedule.domain.model.TaskPath;
import com.bank.cutplan.task.domain.model.Task;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 任务路径分析（需求 V2.0 · 4.16 / F-4.16.1 ~ F-4.16.3，切片 S-10）。
 *
 * <p>双向遍历：从选中任务沿反向边求全部祖先前置、沿正向边求全部后代后继，
 * 两份集合加上自身按拓扑序拼成「链」。祖先集合对「取前置」封闭（A 是 S 的祖先，
 * 则 A 的祖先也是 S 的祖先），所以任意两个链上节点之间的通路整条都在链内，
 * 在链的诱导子图上找驱动路径不会漏掉链外的中转节点。
 *
 * <p><b>驱动路径不另算一套</b>：关键标记与时差一律取自 4.13 的 {@link CriticalPathResult}
 * （同一次逆推的结果），本类只做「在已标关键的子图上找最长一条链」——不重算 ES/EF/LS/LF，
 * 避免两套算法在不同日历下给出互相矛盾的结论。权重为任务工期（自然分钟，来自
 * {@link Task#duration()}），并列时取拓扑序靠前的那条，保证同样输入结果稳定。
 *
 * <p>链内没有任何关键任务（例如整条链都有时差）时 {@code drivingPath} 为空表：
 * 「最长的一段」不存在，不退回「随便挑一条」。
 */
public final class PathAnalyzer {

    /**
     * 分析指定任务的上下游链路。
     *
     * @param graph        依赖图
     * @param order        全图拓扑序（与 {@code criticalPath} 出自同一张图）
     * @param tasksByPk    计划内任务（取工期用，缺失按 0 工期计）
     * @param criticalPath 4.13 关键路径结果（唯一的关键判定来源）
     * @param taskPk       选中任务主键；不在图中时返回空结果
     */
    public TaskPath analyze(DependencyGraph graph, TopoSort.TopoOrder order,
                            Map<Long, Task> tasksByPk, CriticalPathResult criticalPath,
                            long taskPk) {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(tasksByPk, "tasksByPk");
        Objects.requireNonNull(criticalPath, "criticalPath");
        if (!graph.contains(taskPk)) {
            return TaskPath.empty(taskPk);
        }

        Set<Long> ancestors = traverse(graph, taskPk, true);
        Set<Long> descendants = traverse(graph, taskPk, false);

        Comparator<Long> byTopo = Comparator.comparingInt(order::positionOf);
        List<Long> ancestorList = ancestors.stream().sorted(byTopo).toList();
        List<Long> descendantList = descendants.stream().sorted(byTopo).toList();
        List<Long> chain = new ArrayList<>(ancestors.size() + descendants.size() + 1);
        chain.addAll(ancestorList);
        chain.add(taskPk);
        chain.addAll(descendantList);
        chain = chain.stream().distinct().sorted(byTopo).toList();

        List<Long> driving = drivingPath(graph, chain, tasksByPk, criticalPath);
        TaskFloat self = criticalPath.tasks().get(taskPk);
        return new TaskPath(taskPk, ancestorList, descendantList, chain, driving,
            self != null && self.critical(),
            self == null ? null : self.totalFloatMinutes());
    }

    /** 传递闭包遍历：{@code backward=true} 取全部祖先，否则取全部后代；均不含 {@code seed}。 */
    private static Set<Long> traverse(DependencyGraph graph, long seed, boolean backward) {
        Set<Long> seen = new HashSet<>();
        ArrayDeque<Long> queue = new ArrayDeque<>();
        queue.add(seed);
        while (!queue.isEmpty()) {
            long cur = queue.poll();
            List<Long> next = backward ? graph.predecessorsOf(cur) : graph.successorsOf(cur);
            for (Long pk : next) {
                if (pk != seed && seen.add(pk)) {
                    queue.add(pk);
                }
            }
        }
        return seen;
    }

    /**
     * 链内关键子图上的最长链（按工期和）。
     *
     * <p>三种边界都要钉住：链内无关键任务 → 空表；只有一个关键任务 → 单元素链；
     * 关键任务之间没有直接依赖边 → 拆成两条链，各算各的，绝不把它们硬接成一条。
     */
    private static List<Long> drivingPath(DependencyGraph graph, List<Long> chain,
                                          Map<Long, Task> tasksByPk,
                                          CriticalPathResult criticalPath) {
        List<Long> critical = chain.stream().filter(criticalPath::isCritical).toList();
        if (critical.isEmpty()) {
            return List.of();
        }
        Set<Long> inChainCritical = new HashSet<>(critical);
        Map<Long, Long> best = new HashMap<>();
        Map<Long, Long> prev = new HashMap<>();
        List<Long> longest = List.of();
        long longestWeight = -1;
        for (Long pk : critical) {
            long weight = durationOf(tasksByPk.get(pk));
            long bestWeight = weight;
            Long bestPrev = null;
            for (Long pred : graph.predecessorsOf(pk)) {
                if (!inChainCritical.contains(pred)) {
                    continue;
                }
                long candidate = best.getOrDefault(pred, 0L) + weight;
                if (candidate > bestWeight) {
                    bestWeight = candidate;
                    bestPrev = pred;
                }
            }
            best.put(pk, bestWeight);
            prev.put(pk, bestPrev);
            if (bestWeight > longestWeight) {
                longestWeight = bestWeight;
                longest = rebuild(prev, pk);
            }
        }
        return longest;
    }

    /** 沿前驱指针回溯成拓扑序链。 */
    private static List<Long> rebuild(Map<Long, Long> prev, Long tail) {
        List<Long> out = new ArrayList<>();
        for (Long cur = tail; cur != null; cur = prev.get(cur)) {
            out.add(cur);
        }
        java.util.Collections.reverse(out);
        return out;
    }

    private static long durationOf(Task task) {
        return task == null || task.duration() == null ? 0L : task.duration().minutes();
    }
}
