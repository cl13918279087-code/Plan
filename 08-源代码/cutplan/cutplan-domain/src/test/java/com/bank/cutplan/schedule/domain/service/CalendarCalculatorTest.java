package com.bank.cutplan.schedule.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.WorkPeriod;
import com.bank.cutplan.shared.BusinessException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-S2-06：日历顺延与工时累加。
 *
 * <p>基准日历：周一至周五，09:00–12:00 + 13:00–18:00（每天 480 分钟）。
 * 2026-12-21 是周一。
 */
class CalendarCalculatorTest {

    private static final ZoneId ZONE = CalendarCalculator.DEFAULT_ZONE;
    private static final long CAL_ID = 7L;

    private static PlanCalendar workCalendar(List<LocalDate> holidays) {
        PlanCalendar cal = PlanCalendar.create(1L, "5×8 工作日", 480,
            List.of(1, 2, 3, 4, 5),
            List.of(new WorkPeriod(LocalTime.of(9, 0), LocalTime.of(12, 0)),
                new WorkPeriod(LocalTime.of(13, 0), LocalTime.of(18, 0))),
            holidays);
        cal.restoreIdentity(CAL_ID);
        return cal;
    }

    private static CalendarCalculator calc(PlanCalendar cal) {
        return CalendarCalculator.of(cal);
    }

    private static Instant at(int day, int hour, int minute) {
        return LocalDateTime.of(2026, 12, day, hour, minute).atZone(ZONE).toInstant();
    }

    @Test
    @DisplayName("午休不可排：11:00 起 120 分钟，跨过午休，收在 14:00")
    void skipsLunchBreak() {
        Instant finish = calc(workCalendar(List.of()))
            .addWorking(at(21, 11, 0), Duration.ofMinutes(120), CAL_ID);

        assertThat(finish).isEqualTo(at(21, 14, 0));
    }

    @Test
    @DisplayName("落在午休里的开始时刻推到 13:00")
    void alignStartSkipsLunch() {
        Instant start = calc(workCalendar(List.of())).alignStart(at(21, 12, 30), CAL_ID);

        assertThat(start).isEqualTo(at(21, 13, 0));
    }

    @Test
    @DisplayName("早于上班时间：顺延到当天 09:00")
    void alignStartBeforeWork() {
        Instant start = calc(workCalendar(List.of())).alignStart(at(21, 7, 0), CAL_ID);

        assertThat(start).isEqualTo(at(21, 9, 0));
    }

    @Test
    @DisplayName("周六开工顺延到下周一 09:00（跨周末）")
    void alignStartSkipsWeekend() {
        Instant start = calc(workCalendar(List.of())).alignStart(at(26, 10, 0), CAL_ID);

        assertThat(start).isEqualTo(at(28, 9, 0));
    }

    @Test
    @DisplayName("节假日整天跳过：周一放假则顺延到周二")
    void skipsHoliday() {
        CalendarCalculator calculator = calc(workCalendar(List.of(LocalDate.of(2026, 12, 21))));

        assertThat(calculator.alignStart(at(21, 10, 0), CAL_ID))
            .isEqualTo(at(22, 9, 0));
    }

    @Test
    @DisplayName("周五 17:00 起 120 分钟：先用掉当日 60 分钟，余下周一 09:00–10:00")
    void crossesWeekend() {
        Instant finish = calc(workCalendar(List.of()))
            .addWorking(at(25, 17, 0), Duration.ofMinutes(120), CAL_ID);

        assertThat(finish).isEqualTo(at(28, 10, 0));
    }

    @Test
    @DisplayName("工期跨多个工作日：3000 分钟 = 6 个工作日 + 120 分钟")
    void spansManyWorkdays() {
        // 480×6 = 2880，剩 120 → 第 7 个工作日（次周二）09:00–11:00
        Instant finish = calc(workCalendar(List.of()))
            .addWorking(at(21, 9, 0), Duration.ofMinutes(3000), CAL_ID);

        assertThat(finish).isEqualTo(at(29, 11, 0));
    }

    @Test
    @DisplayName("恰好在收工时刻完成：返回下班点，不跳到次日")
    void finishesAtClosingTime() {
        Instant finish = calc(workCalendar(List.of()))
            .addWorking(at(21, 9, 0), Duration.ofMinutes(480), CAL_ID);

        assertThat(finish).isEqualTo(at(21, 18, 0));
    }

    @Test
    @DisplayName("工期为 0：只做顺延，不推进时间")
    void zeroDurationOnlyAligns() {
        Instant finish = calc(workCalendar(List.of()))
            .addWorking(at(21, 12, 30), Duration.ZERO, CAL_ID);

        assertThat(finish).isEqualTo(at(21, 13, 0));
    }

    @Test
    @DisplayName("7×24 日历等价于连续计算：与 continuous() 结果一致")
    void continuousCalendarMatchesContinuous() {
        PlanCalendar always = PlanCalendar.continuous(1L, "全天候");
        always.restoreIdentity(CAL_ID);
        CalendarCalculator calculator = calc(always);

        Instant start = at(26, 3, 17);
        assertThat(calculator.alignStart(start, CAL_ID)).isEqualTo(start);
        assertThat(calculator.addWorking(start, Duration.ofMinutes(5000), CAL_ID))
            .isEqualTo(WorkingTimeCalculator.continuous().addWorking(start, Duration.ofMinutes(5000), CAL_ID));
    }

    @Test
    @DisplayName("任务不带日历 id：退回默认日历，不抛空指针")
    void nullCalendarIdUsesFallback() {
        Instant start = calc(workCalendar(List.of())).alignStart(at(26, 10, 0), null);

        assertThat(start).isEqualTo(at(28, 9, 0));
    }

    @Test
    @DisplayName("顺延到下一个工作日时发现未来全在放假：报「没有可用工作日」")
    void startOfNextWorkingDayThrowsWhenFutureIsAllHoliday() {
        // 只有「当天」是工作日，之后十年全是节假日
        List<LocalDate> holidays = new java.util.ArrayList<>();
        for (int i = 1; i <= 3700; i++) {
            holidays.add(LocalDate.of(2026, 12, 21).plusDays(i));
        }
        PlanCalendar onlyToday = workCalendar(holidays);

        // 17:00 起 120 分钟：当日只剩 60 分钟，余下要去次日——而次日之后全是假期
        assertThatThrownBy(() -> calc(onlyToday)
            .addWorking(at(21, 17, 0), Duration.ofMinutes(120), CAL_ID))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).renderMessage())
                .contains("日历没有可用工作日"));
    }

    @Test
    @DisplayName("收工后起算：当天没有剩余工作时段，顺延到下一个工作日开工（不是原地回绕）")
    void startsNextWorkingDayWhenNoPeriodLeft() {
        // 18:00 是最后一个时段的终点，此刻起算 60 分钟只能落到次日 09:00–10:00。
        // 这一支若写成「用当天时段硬算」，排出来的完成时间会早于开始时间，且不报错。
        Instant finish = calc(workCalendar(List.of()))
            .addWorking(at(21, 18, 0), Duration.ofMinutes(60), CAL_ID);

        assertThat(finish).isEqualTo(at(22, 10, 0));
    }

    @Test
    @DisplayName("收工后起算且次日是节假日：继续往后找，落到再下一个工作日")
    void skipsHolidayAfterWorkEnds() {
        Instant finish = calc(workCalendar(List.of(LocalDate.of(2026, 12, 22))))
            .addWorking(at(21, 18, 0), Duration.ofMinutes(60), CAL_ID);

        assertThat(finish).isEqualTo(at(23, 10, 0));
    }
}
