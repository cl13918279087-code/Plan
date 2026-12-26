package com.bank.cutplan.schedule.domain.model;

import java.util.List;

/**
 * 任务路径分析结果（需求 V2.0 · 4.16，切片 S-10）。
 *
 * <p>只读快照，全部主键均按拓扑序排列（同一份 {@code TopoSort.TopoOrder}，与关键路径分析
 * 用的是同一份，故两份结果可以直接并排比对）。
 *
 * <p>字段口径：
 * <ul>
 *   <li>{@code ancestors}：全部祖先前置（传递闭包，不含自身），按拓扑序——最上游在前；</li>
 *   <li>{@code descendants}：全部后代后继（传递闭包，不含自身），按拓扑序；</li>
 *   <li>{@code chain}：{@code ancestors + 自身 + descendants} 去重后的拓扑序，即前端要整体
 *       高亮的那条链；</li>
 *   <li>{@code drivingPath}：链内由关键任务（TF=0，取自 4.13 的 {@link CriticalPathResult}）
 *       连成的最长一段；链内没有关键任务时为空表，**不编造**；</li>
 *   <li>{@code critical} / {@code totalFloatMinutes}：选中任务自身的时差标记；未参与关键路径
 *       分析（如未排期）时 {@code totalFloatMinutes} 为 null，{@code critical} 为 false。</li>
 * </ul>
 */
public record TaskPath(long taskPk, List<Long> ancestors, List<Long> descendants,
                       List<Long> chain, List<Long> drivingPath, boolean critical,
                       Long totalFloatMinutes) {

    public TaskPath {
        ancestors = ancestors == null ? List.of() : List.copyOf(ancestors);
        descendants = descendants == null ? List.of() : List.copyOf(descendants);
        chain = chain == null ? List.of() : List.copyOf(chain);
        drivingPath = drivingPath == null ? List.of() : List.copyOf(drivingPath);
    }

    /** 图中没有该任务时的空结果：不编造链路。 */
    public static TaskPath empty(long taskPk) {
        return new TaskPath(taskPk, List.of(), List.of(), List.of(), List.of(), false, null);
    }
}
