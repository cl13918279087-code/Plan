package com.bank.cutplan.task.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 截止日期解耦（需求 V2.0 §4.24，切片 S-14）：只做校验与预警，不参与排程。 */
@DisplayName("任务截止日期")
class TaskDeadlineTest {

    private static final Instant CUTOVER = Instant.parse("2026-12-13T15:00:00Z");

    private static Task newTask() {
        return Task.create(1L, TaskId.of("000200"), "截止日期任务", null, WbsCode.root(1), 1);
    }

    @Test
    @DisplayName("默认无截止；设置后可清除")
    void setAndClear() {
        Task t = newTask();
        assertThat(t.deadline()).isNull();

        t.changeDeadline(CUTOVER);
        assertThat(t.deadline()).isEqualTo(CUTOVER);

        t.changeDeadline(null);
        assertThat(t.deadline()).as("传 null 表示撤销截止日期").isNull();
    }

    @Test
    @DisplayName("设截止日期不得改写排程约束与计划时间，也不产生领域事件")
    void deadlineDoesNotTouchScheduleState() {
        Task t = newTask();
        t.changeConstraint(ConstraintType.FNLT, CUTOVER.minusSeconds(3600));
        t.changeTime(TimeRange.of(CUTOVER.minusSeconds(7200), CUTOVER.minusSeconds(3600)),
            ChangeCause.MANUAL, true);
        t.pullEvents();

        t.changeDeadline(CUTOVER);

        assertThat(t.deadline()).isEqualTo(CUTOVER);
        // 用 FNLT 表达截止正是 V2.0 要拆开的耦合：改截止日期不能把排程约束一起改掉
        assertThat(t.constraintType()).isEqualTo(ConstraintType.FNLT);
        assertThat(t.constraintDate()).isEqualTo(CUTOVER.minusSeconds(3600));
        assertThat(t.planTime().finish()).isEqualTo(CUTOVER.minusSeconds(3600));
        assertThat(t.peekEvents()).as("截止日期是校验用字段，不触发排程事件").isEmpty();
    }

    @Test
    @DisplayName("ASAP 任务也能设截止日期：约束保持 ASAP（不被迫带日期）")
    void asapTaskCanHoldDeadline() {
        Task t = newTask();
        t.changeConstraint(ConstraintType.ASAP, null);
        t.changeDeadline(CUTOVER);

        assertThat(t.constraintType()).isEqualTo(ConstraintType.ASAP);
        assertThat(t.constraintDate()).isNull();
        assertThat(t.deadline()).isEqualTo(CUTOVER);
    }
}
