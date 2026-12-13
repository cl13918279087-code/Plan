package com.bank.cutplan.schedule.domain.service;

import com.bank.cutplan.task.domain.model.Task;
import java.time.Instant;

/**
 * 约束处理策略（SNET/MSO/MFO/FNLT）。
 *
 * <p>抽成接口而不是写进 {@code Scheduler}：约束规则是业务确认的易变项
 * （FNLT 只告警不前移就是 2026-12-12 才定下的），而正推骨架不该跟着改。
 * T-S2-05 只用 {@link #none()} 跑通 FS 骨架，T-S2-07 再提供完整实现。
 */
public interface ConstraintPolicy {

    /**
     * 在日历顺延之后、计算完成时间之前调整开始时刻。
     *
     * @param task 当前任务（约束类型与 constraintDate 从它取）
     * @param start 已按日历顺延、已不早于计划开始的候选开始时刻
     * @return 调整后的开始时刻
     */
    Instant adjustStart(Task task, Instant start);

    /** 不处理任何约束：仅用于 S2-05 的 FS 骨架与单元测试。 */
    static ConstraintPolicy none() {
        return (task, start) -> start;
    }
}