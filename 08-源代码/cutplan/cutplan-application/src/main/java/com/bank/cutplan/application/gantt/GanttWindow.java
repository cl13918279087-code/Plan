package com.bank.cutplan.application.gantt;

import java.time.Instant;
import java.util.List;

/**
 * 甘特视窗数据（A-14，设计 §7.3）。
 *
 * <p>一次返回「视窗内的任务 + 这些任务之间的依赖」。依赖必须跟着任务一起给：
 * 依赖线画不出来，前端就只能画一堆孤零零的条。
 *
 * <p>{@code total} 是视窗内的任务总数（不含分页截断），前端据此决定要不要继续取下一页。
 */
public record GanttWindow(
    Long planId,
    List<GanttTask> tasks,
    List<GanttDependency> dependencies,
    int total,
    int page,
    int size
) {

    public GanttWindow {
        tasks = List.copyOf(tasks);
        dependencies = List.copyOf(dependencies);
    }

    /**
     * 视窗内的一个任务。
     *
     * <p>刻意比任务列表少几个字段：甘特不需要「负责人的工号」「执行人列表」这些，
     * 而视窗一次可能返回几百条，字段越少，首屏越快。
     */
    public record GanttTask(
        Long taskPk,
        String taskId,
        Long parentPk,
        String wbsCode,
        int level,
        boolean isSummary,
        boolean isMilestone,
        boolean timeLocked,
        String name,
        Instant planStart,
        Instant planFinish,
        int durationMinutes,
        int progress,
        String status,
        int version,
        boolean isCritical,
        Integer totalFloatMinutes,
        boolean active
    ) {
        /**
         * 关键路径标红（S-05，需求 4.13.3）用的两个派生字段。
         *
         * <p>{@code isCritical} 只认落库值（重算时算出，不在查询时现算，4.13.2）；
         * {@code totalFloatMinutes} 为 null 表示尚未计算，负值表示不可行（不得当关键）。
         * 前端图例开关只管渲染，不改这两个值。
         */
    }

    /** 视窗内的一条依赖。 */
    public record GanttDependency(
        Long depId,
        Long predecessorId,
        Long successorId,
        String depType,
        int lagMinutes,
        boolean isCritical
    ) {
    }
}
