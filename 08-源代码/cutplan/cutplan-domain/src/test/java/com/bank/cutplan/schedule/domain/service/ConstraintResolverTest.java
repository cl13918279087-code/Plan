package com.bank.cutplan.schedule.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.WorkPeriod;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-S2-07：约束处理（SNET/MSO/MFO/FNLT）。
 *
 * <p>日历：周一至周五 09:00–12:00 + 13:00–18:00；2026-12-21 是周一。
 */
class ConstraintResolverTest {

    private static final ZoneId ZONE = CalendarCalculator.DEFAULT_ZONE;
    private static final long CAL_ID = 9L;
    private static final long PLAN_ID = 1L;

    private static CalendarCalculator calendar() {
        PlanCalendar cal = PlanCalendar.create(PLAN_ID, "5×8", 480,
            List.of(1, 2, 3, 4, 5),
            List.of(new WorkPeriod(LocalTime.of(9, 0), LocalTime.of(12, 0)),
                new WorkPeriod(LocalTime.of(13, 0), LocalTime.of(18, 0))),
            List.of());
        cal.restoreIdentity(CAL_ID);
        return CalendarCalculator.of(cal);
    }

    private static ConstraintResolver resolver() {
        return new ConstraintResolver(calendar());
    }

    private static Instant at(int day, int hour, int minute) {
        return LocalDateTime.of(2026, 12, day, hour, minute).atZone(ZONE).toInstant();
    }

    private static Task task(long pk, int durationMinutes, ConstraintType type, Instant constraint) {
        Task t = Task.create(PLAN_ID, TaskId.ofSequence(pk), "T" + pk, null, WbsCode.root(1), 1);
        t.restoreIdentity(pk, 0);
        Instant start = at(21, 9, 0);
        t.changeTime(TimeRange.of(start, start.plus(Duration.ofMinutes(durationMinutes))),
            ChangeCause.MANUAL, true);
        t.changeConstraint(type, constraint);
        return t;
    }

    @Test
    @DisplayName("ASAP：不干预推导结果")
    void asapKeepsStart() {
        Task t = task(1, 60, ConstraintType.ASAP, null);

        assertThat(resolver().adjustStart(t, at(21, 11, 0))).isEqualTo(at(21, 11, 0));
    }

    @Test
    @DisplayName("SNET 晚于推导值：抬到约束时刻，并顺延掉午休")
    void snetRaisesAndAligns() {
        Task t = task(1, 60, ConstraintType.SNET, at(21, 12, 30));

        assertThat(resolver().adjustStart(t, at(21, 10, 0))).isEqualTo(at(21, 13, 0));
    }

    @Test
    @DisplayName("SNET 早于推导值：不动，前置关系优先")
    void snetDoesNotPullEarlier() {
        Task t = task(1, 60, ConstraintType.SNET, at(21, 9, 0));

        assertThat(resolver().adjustStart(t, at(21, 15, 0))).isEqualTo(at(21, 15, 0));
    }

    @Test
    @DisplayName("MSO 硬约束：覆盖推导结果")
    void msoOverridesStart() {
        Task t = task(1, 60, ConstraintType.MSO, at(21, 16, 0));

        assertThat(resolver().adjustStart(t, at(21, 10, 0))).isEqualTo(at(21, 16, 0));
    }

    @Test
    @DisplayName("MSO 落在非工作时刻：顺延到下一段开始")
    void msoAlignsToWorkingTime() {
        Task t = task(1, 60, ConstraintType.MSO, at(21, 12, 20));

        assertThat(resolver().adjustStart(t, at(21, 10, 0))).isEqualTo(at(21, 13, 0));
    }

    @Test
    @DisplayName("MFO 硬约束：从完成时刻倒推，先用完当日上午的剩余时段，不足才退到上一工作日")
    void mfoBacksOffWorkingTime() {
        // 完成周一 14:00、工期 180：下午 13:00–14:00 吃掉 60，余 120 回到上午 09:00–12:00 内的 10:00–12:00。
        // 修正前这里期望的是「上周五 16:00」——那是反推跳过了当日上午整个时段的缺陷（L-69），
        // 已由 CalendarCalculator 的 prevMoment 修好；本条断言随之按正确语义改写。
        Task t = task(1, 180, ConstraintType.MFO, at(21, 14, 0));

        assertThat(resolver().adjustStart(t, at(21, 9, 0))).isEqualTo(at(21, 10, 0));
    }

    @Test
    @DisplayName("MFO 倒推跨到上一工作日：周一 09:30 完成、工期 120，应回到上周五 16:30")
    void mfoCrossesToPreviousDay() {
        Task t = task(1, 120, ConstraintType.MFO, at(21, 9, 30));

        assertThat(resolver().adjustStart(t, at(21, 9, 0))).isEqualTo(at(18, 16, 30));
    }

    @Test
    @DisplayName("FNLT 被突破：只产出告警文案，开始时刻不动")
    void fnltReportsWithoutMoving() {
        Task t = task(1, 120, ConstraintType.FNLT, at(21, 11, 0));
        TimeRange planned = TimeRange.of(at(21, 10, 0), at(21, 12, 0));

        assertThat(resolver().adjustStart(t, at(21, 10, 0))).isEqualTo(at(21, 10, 0));
        assertThat(resolver().violations(t, planned)).hasSize(1);
        assertThat(resolver().violations(t, planned).get(0)).contains("超出 60 分钟");
    }

    @Test
    @DisplayName("FNLT 未突破：没有告警")
    void fnltWithinDeadlineIsSilent() {
        Task t = task(1, 120, ConstraintType.FNLT, at(21, 11, 0));
        TimeRange planned = TimeRange.of(at(21, 9, 0), at(21, 11, 0));

        assertThat(resolver().violations(t, planned)).isEmpty();
    }

    @Test
    @DisplayName("非 FNLT 约束不产生完成时刻告警")
    void otherConstraintsNeverWarn() {
        Task snET = task(1, 120, ConstraintType.SNET, at(21, 9, 0));
        TimeRange planned = TimeRange.of(at(21, 9, 0), at(21, 20, 0));

        assertThat(resolver().violations(snET, planned)).isEmpty();
    }

    @Test
    @DisplayName("MSO 被抬到约束日之后：告警写明晚多少分钟（G-77-1）")
    void msoLaterThanConstraintWarns() {
        // 约束日早于计划开始，被 notBeforeProject 抬到计划开始 —— 不再「必须开始于」而无告警
        Task t = task(1, 60, ConstraintType.MSO, at(21, 9, 0));
        TimeRange planned = TimeRange.of(at(21, 12, 0), at(21, 13, 0));

        assertThat(resolver().violations(t, planned)).hasSize(1);
        assertThat(resolver().violations(t, planned).get(0)).contains("晚 180 分钟");
    }

    @Test
    @DisplayName("MSO 正好落在约束日：没有告警")
    void msoOnConstraintIsSilent() {
        Task t = task(1, 60, ConstraintType.MSO, at(21, 10, 0));
        TimeRange planned = TimeRange.of(at(21, 10, 0), at(21, 11, 0));

        assertThat(resolver().violations(t, planned)).isEmpty();
    }

    @Test
    @DisplayName("MFO 完成晚于约束时刻：告警写明晚多少分钟（G-77-1）")
    void mfoLaterThanConstraintWarns() {
        Task t = task(1, 60, ConstraintType.MFO, at(21, 11, 0));
        TimeRange planned = TimeRange.of(at(21, 10, 0), at(21, 11, 30));

        assertThat(resolver().violations(t, planned)).hasSize(1);
        assertThat(resolver().violations(t, planned).get(0)).contains("晚 30 分钟");
    }

    @Test
    @DisplayName("MFO 按时完成：没有告警")
    void mfoOnTimeIsSilent() {
        Task t = task(1, 60, ConstraintType.MFO, at(21, 11, 0));
        TimeRange planned = TimeRange.of(at(21, 10, 0), at(21, 11, 0));

        assertThat(resolver().violations(t, planned)).isEmpty();
    }
}
