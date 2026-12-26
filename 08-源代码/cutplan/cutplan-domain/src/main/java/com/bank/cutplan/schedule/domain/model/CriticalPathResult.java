package com.bank.cutplan.schedule.domain.model;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 关键路径分析结果（需求 V2.0 · 4.13.1）。
 *
 * <p>只读快照：每个任务的 ES/EF/LS/LF、按工作日计的总时差，以及
 * 「关键（TF=0）」「不可行（TF<0）」两份清单。关键路径可能并存多条，
 * 因此 {@link #critical()} 是清单而不是单条链路。
 *
 * @param tasks       任务主键 → 时差明细（按拓扑序，便于报表与快照比对）
 * @param critical    关键任务主键（TF = 0）
 * @param infeasible  不可行任务主键（TF < 0），不与关键路径混标
 */
public record CriticalPathResult(Map<Long, TaskFloat> tasks,
                                 List<Long> critical,
                                 List<Long> infeasible) {

    public CriticalPathResult {
        // 保留传入的拓扑序遍历顺序：Map.copyOf 不保证顺序，报表/快照比对会变成随机序
        tasks = Collections.unmodifiableMap(new LinkedHashMap<>(tasks));
        critical = List.copyOf(critical);
        infeasible = List.copyOf(infeasible);
    }

    /** 没有任何已排期任务时的空结果。 */
    public static CriticalPathResult empty() {
        return new CriticalPathResult(Map.of(), List.of(), List.of());
    }

    /**
     * 单个任务的时差明细。
     *
     * @param taskPk           任务主键
     * @param totalFloatMinutes 总时差（工作日分钟，取最紧方向）；负值表示不可行
     * @param critical         是否关键（TF = 0）
     * @param infeasible       是否不可行（TF < 0）
     * @param earlyStart       最早开始（正推 ES）
     * @param earlyFinish      最早完成（正推 EF）
     * @param lateStart        最晚开始（逆推 LS）
     * @param lateFinish       最晚完成（逆推 LF）
     */
    public record TaskFloat(long taskPk, long totalFloatMinutes, boolean critical,
                            boolean infeasible, Instant earlyStart, Instant earlyFinish,
                            Instant lateStart, Instant lateFinish) {
    }

    /** 指定任务是否关键；未参与分析的任务返回 false。 */
    public boolean isCritical(long taskPk) {
        TaskFloat f = tasks.get(taskPk);
        return f != null && f.critical();
    }
}
