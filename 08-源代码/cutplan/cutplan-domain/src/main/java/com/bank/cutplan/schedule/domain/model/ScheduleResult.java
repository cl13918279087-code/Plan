package com.bank.cutplan.schedule.domain.model;

import com.bank.cutplan.task.domain.model.TimeRange;
import java.util.List;

/**
 * 一次正推计算的结果（T-S2-05）。
 *
 * <p>四块内容，边界必须分清：
 * <ul>
 *   <li>{@code changes} —— 与当前值不同的任务，按拓扑序排列；这是变更集的原料</li>
 *   <li>{@code conflicts} —— 锁定节点被上游挤掉这类「算得出来但不能自动改」的情况</li>
 *   <li>{@code warnings} —— 计算过程中的降级处理（如负 lag 被压到前置开始）</li>
 * </ul>
 *
 * <p>为什么不直接在 Task 上改时间：正推是纯计算，落库由 T-S2-09/T-S2-10 的预览与应用负责。
 * 让计算顺手写库，会让「预览」这个功能根本没法实现。
 *
 * <p>{@code closureMs} 与 {@code forwardMs} 分开报：闭包是位图 BFS，
 * 正推是逐节点推算，两者的耗时特征完全不同，混在一起就看不出是「图太大」
 * 还是「日历算得慢」。
 */
public record ScheduleResult(
    List<TaskShift> changes,
    List<ScheduleConflict> conflicts,
    List<ScheduleWarning> warnings,
    int closureSize,
    long closureMs,
    long forwardMs
) {

    public ScheduleResult {
        changes = List.copyOf(changes);
        conflicts = List.copyOf(conflicts);
        warnings = List.copyOf(warnings);
    }

    public boolean hasChanges() {
        return !changes.isEmpty();
    }

    /** 单个任务的时间推移。{@code before} 为 null 表示该任务此前没有计划时间。 */
    public record TaskShift(Long taskPk, TimeRange before, TimeRange after) {
    }

    /**
     * 冲突：锁定节点的时间被上游要求挤掉。
     *
     * <p>不阻断保存——锁定是人的意图，自动改它就是越权；但必须让前端亮红角标，
     * 否则用户会以为锁定失效了。
     */
    public record ScheduleConflict(Long taskPk, ConflictType type, String detail) {
    }

    /** 计算告警：结果可用，但发生了降级处理，需要让用户/日志知道。 */
    public record ScheduleWarning(Long taskPk, String code, String detail) {
    }

    /** 冲突类型。一期只有约束被破坏一种。 */
    public enum ConflictType {
        /** 前驱要求晚于锁定/约束时间 */
        CONSTRAINT_BROKEN
    }
}