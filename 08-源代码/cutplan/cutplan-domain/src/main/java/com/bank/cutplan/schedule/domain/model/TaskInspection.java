package com.bank.cutplan.schedule.domain.model;

import java.time.Instant;
import java.util.List;

/**
 * 任务检查器结果（需求 V2.0 · 4.15 / F-4.15.1 ~ F-4.15.3）。
 *
 * <p>只读快照：不改 {@link com.bank.cutplan.task.domain.model.Task}。五类因素按
 * {@link FactorKind} 的声明顺序返回（人工约束 → 驱动前置 → 日历顺延 → 时间锁定 → 项目起点），
 * 与需求 4.15.1 的优先级一致。
 *
 * <p>两个口径必须分清，否则「可提前多少」会变成假数字：
 * <ul>
 *   <li><b>工作分钟</b>：前置、约束、锁定三类因素的提前量按工作日历计（与关键路径的时差同口径）；</li>
 *   <li><b>自然分钟</b>：日历顺延的提前量按 24×7 反事实计——周五 18:00 的前置推到周一 09:00，
 *       若日历不限制就能周五 18:00 开工，跨的是 3780 自然分钟，而其中「工作分钟」为 0。
 *       按工作分钟报会让日历因素永远显示 0，用户看不出是日历在拖。</li>
 * </ul>
 *
 * @param taskPk             任务主键
 * @param plannedStart       当前计划开始；未排期时为 null
 * @param plannedFinish      当前计划完成；未排期时为 null
 * @param factors            驱动因素（按优先级排序，空表示未排期）
 * @param dominantSource     整体推后来源（4.15.3：改依赖还是改日历）；未排期为 null
 * @param totalDelayMinutes  相对项目起点已推后的工作分钟
 */
public record TaskInspection(long taskPk,
                             Instant plannedStart,
                             Instant plannedFinish,
                             List<DriverFactor> factors,
                             DelaySource dominantSource,
                             long totalDelayMinutes) {

    /** 驱动器类型；声明顺序即优先级（需求 4.15.1 的五项）。 */
    public enum FactorKind {
        MANUAL_CONSTRAINT,
        DRIVEN_PREDECESSOR,
        CALENDAR_SHIFT,
        TIME_LOCK,
        PROJECT_START
    }

    /** 整体推后来源（需求 4.15.3）。 */
    public enum DelaySource {
        MANUAL_CONSTRAINT,
        PREDECESSOR,
        CALENDAR,
        TIME_LOCK,
        PROJECT_START
    }

    /**
     * 一条驱动因素及其反事实。
     *
     * @param kind            类型
     * @param relatedTaskPk   相关前置主键（仅 DRIVEN_PREDECESSOR 非空）
     * @param at              该因素给出的时刻：约束日期 / 前置要求的最早开工 / 顺延后的开工 / 锁定值 / 项目起点
     * @param gainMinutes     若无此因素可提前的分钟数（前置/约束/锁定按工作分钟；日历按自然分钟）
     * @param wallDelayMinutes 日历顺延的自然分钟；仅 CALENDAR_SHIFT 非 0
     * @param detail          可读说明
     */
    public record DriverFactor(FactorKind kind,
                               Long relatedTaskPk,
                               Instant at,
                               long gainMinutes,
                               long wallDelayMinutes,
                               String detail) {
    }

    /** 未排期任务的空结果：没有驱动因素可言，不得编造 0 时刻。 */
    public static TaskInspection unscheduled(long taskPk) {
        return new TaskInspection(taskPk, null, null, List.of(), null, 0);
    }

    public boolean scheduled() {
        return plannedStart != null;
    }
}
