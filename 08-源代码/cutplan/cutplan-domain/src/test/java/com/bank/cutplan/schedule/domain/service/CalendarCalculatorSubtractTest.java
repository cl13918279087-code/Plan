package com.bank.cutplan.schedule.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.WorkPeriod;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-S2-06 反向路径：从完成时刻倒推开工时刻（{@code subtractWorking}）。
 *
 * <p>正向 {@code addWorking} 在 {@code CalendarCalculatorTest} 里已经钉住，反向却一直是空的——
 * 而反向往在用得更多：现场「任务必须 18:00 前干完，那最晚什么时候开工」比
 * 「09:00 开工什么时候干完」问得勤。两条路径的边界（午休、周末、收工时刻）必须对称。
 *
 * <p>基准日历同前：周一至周五，09:00–12:00 + 13:00–18:00（每天 480 分钟）。
 * 2026-12-21 是周一，25 是周五，26/27 是周末。
 */
@DisplayName("CalendarCalculator 反向推算")
class CalendarCalculatorSubtractTest {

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

    private static Instant subtract(int day, int hour, int minute, long minutes) {
        return calc(workCalendar(List.of()))
            .subtractWorking(at(day, hour, minute), Duration.ofMinutes(minutes), CAL_ID);
    }

    @Test
    @DisplayName("14:00 倒推 120 分钟：吃掉下午 60 分钟，余下从上午 11:00 起算，落在 11:00")
    void subtractSkipsLunchBackwards() {
        assertThat(subtract(21, 14, 0, 120)).isEqualTo(at(21, 11, 0));
    }

    @Test
    @DisplayName("周一 10:00 倒推 120 分钟：跨周末回到上周五 17:00")
    void subtractCrossesWeekend() {
        // 周一 09:00–10:00 只有 60 分钟，还差 60 → 上周五最后一段 17:00–18:00
        assertThat(subtract(28, 10, 0, 120)).isEqualTo(at(25, 17, 0));
    }

    @Test
    @DisplayName("长时间倒推：3000 分钟 = 6 个工作日 + 120 分钟，落到 12 月 21 日 09:00")
    void subtractSpansManyWorkdays() {
        // 12/29(二) 09:00–11:00 用掉 120，余 2880；12/28、25、24、23、22 各 480 共 2400，
        // 最后 480 正好吃掉 12/21(一)，落在当天 09:00
        assertThat(subtract(29, 11, 0, 3000)).isEqualTo(at(21, 9, 0));
    }

    @Test
    @DisplayName("恰好一整天：18:00 倒推 480 分钟回到当天 09:00，不跨到前一天")
    void subtractExactlyOneWorkday() {
        assertThat(subtract(21, 18, 0, 480)).isEqualTo(at(21, 9, 0));
    }

    @Test
    @DisplayName("完成时刻落在收工之后：先退到 18:00 再倒推（不能拿 20:00 当基准白送 4 小时）")
    void clampsFinishToClosingTime() {
        assertThat(subtract(21, 20, 0, 60)).isEqualTo(at(21, 17, 0));
    }

    @Test
    @DisplayName("完成时刻落在午休里：先退到 12:00 再倒推")
    void clampsFinishToLunchEdge() {
        assertThat(subtract(21, 12, 30, 30)).isEqualTo(at(21, 11, 30));
    }

    @Test
    @DisplayName("完成时刻在开工之前：退到上一个工作日收工时刻再倒推")
    void finishBeforeOpeningGoesToPreviousDay() {
        assertThat(subtract(22, 8, 0, 60)).isEqualTo(at(21, 17, 0));
    }

    @Test
    @DisplayName("工期为 0 或负数：只做顺延，不倒退时间")
    void zeroOrNegativeDurationOnlyAligns() {
        assertThat(subtract(21, 12, 30, 0)).isEqualTo(at(21, 13, 0));
        assertThat(subtract(21, 12, 30, -30)).isEqualTo(at(21, 13, 0));
    }

    @Test
    @DisplayName("7×24 日历：反向推算与连续计算器一致")
    void continuousCalendarMatchesContinuous() {
        PlanCalendar always = PlanCalendar.continuous(1L, "全天候");
        always.restoreIdentity(CAL_ID);
        CalendarCalculator calculator = calc(always);
        Instant finish = at(26, 3, 17);

        assertThat(calculator.subtractWorking(finish, Duration.ofMinutes(5000), CAL_ID))
            .isEqualTo(WorkingTimeCalculator.continuous()
                .subtractWorking(finish, Duration.ofMinutes(5000), CAL_ID));
    }

    @Test
    @DisplayName("未知日历 id：退回默认日历，不抛空指针")
    void unknownCalendarIdUsesFallback() {
        Instant start = calc(workCalendar(List.of()))
            .subtractWorking(at(21, 10, 0), Duration.ofMinutes(60), 999L);

        assertThat(start).isEqualTo(at(21, 9, 0));
    }

    /* ---------------- 以下三条：日历配错时的兜底，不能静默返回一个看似正常的时间 ---------------- */

    @Test
    @DisplayName("产能极小 + 工期极长：正向推进撞上防守上限，报「日历无法容纳该工期」")
    void forwardGuardStopsHopelessSchedule() {
        // 每天只有 1 分钟产能，要 4000 分钟 → 需要 4000 个工作日，超过 MAX_DAYS×时段数
        PlanCalendar tiny = PlanCalendar.create(1L, "一天一分钟", 480,
            List.of(1, 2, 3, 4, 5, 6, 7),
            List.of(new WorkPeriod(LocalTime.of(9, 0), LocalTime.of(9, 1))),
            List.of());
        tiny.restoreIdentity(CAL_ID);

        assertThatThrownBy(() -> calc(tiny)
            .addWorking(at(21, 9, 0), Duration.ofMinutes(4000), CAL_ID))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                assertThat(((BusinessException) e).code()).isEqualTo(ErrorCode.E10001);
                assertThat(((BusinessException) e).renderMessage()).contains("日历无法容纳该工期");
            });
    }

    @Test
    @DisplayName("反向同样有防守上限：不能无限往前找")
    void backwardGuardStopsHopelessSchedule() {
        PlanCalendar tiny = PlanCalendar.create(1L, "一天一分钟", 480,
            List.of(1, 2, 3, 4, 5, 6, 7),
            List.of(new WorkPeriod(LocalTime.of(9, 0), LocalTime.of(9, 1))),
            List.of());
        tiny.restoreIdentity(CAL_ID);

        assertThatThrownBy(() -> calc(tiny)
            .subtractWorking(at(21, 10, 0), Duration.ofMinutes(4000), CAL_ID))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).renderMessage())
                .contains("日历无法容纳该工期"));
    }

    @Test
    @DisplayName("整整十年都是节假日：报「没有可用工作日」，而不是转 3660 次圈后返回原时刻")
    void allHolidaysIsReportedNotSilentlyReturned() {
        List<LocalDate> holidays = new ArrayList<>();
        for (int i = -3700; i <= 3700; i++) {
            holidays.add(LocalDate.of(2026, 12, 21).plusDays(i));
        }
        PlanCalendar closed = workCalendar(holidays);

        // 正向：顺延找不到开工时刻
        assertThatThrownBy(() -> calc(closed).alignStart(at(21, 10, 0), CAL_ID))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).renderMessage())
                .contains("日历没有可用工作时段"));
        // 反向：倒推找不到收工时刻
        assertThatThrownBy(() -> calc(closed)
            .subtractWorking(at(21, 10, 0), Duration.ofMinutes(60), CAL_ID))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).renderMessage())
                .contains("日历没有可用工作时段"));
    }

    @Test
    @DisplayName("倒推到「更早的工作日」时发现过去全在放假：报「没有可用工作日」，而不是无限回溯")
    void endOfPrevWorkingDayThrowsWhenPastIsAllHoliday() {
        // 只有「当天」是工作日，之前十年全是节假日
        List<LocalDate> holidays = new ArrayList<>();
        for (int i = 3700; i >= 1; i--) {
            holidays.add(LocalDate.of(2026, 12, 21).minusDays(i));
        }
        PlanCalendar onlyToday = workCalendar(holidays);

        // 09:30 倒推 120 分钟：当日可用只有 30 分钟，余下必须去更早的工作日——而那一片全是假期
        assertThatThrownBy(() -> calc(onlyToday)
            .subtractWorking(at(21, 9, 30), Duration.ofMinutes(120), CAL_ID))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).renderMessage())
                .contains("日历没有可用工作日"));
    }

    @Test
    @DisplayName("上班前倒推：当天没有可用的前序时段，退到上一个工作日收工（不能原地回绕）")
    void walksBackToPreviousWorkingDay() {
        // 09:00 是当天第一段的起点，此刻倒推 60 分钟只能落到前一工作日 17:00–18:00。
        // 这一支写错会让「最晚开工时间」算在上班之前，用户照做就来不及，而系统不报错。
        Instant start = calc(workCalendar(List.of()))
            .subtractWorking(at(22, 9, 0), Duration.ofMinutes(60), CAL_ID);

        assertThat(start).isEqualTo(at(21, 17, 0));
    }

    @Test
    @DisplayName("上班前倒推且前一日是节假日：继续往前找，落到再上一个工作日")
    void skipsHolidayWalkingBack() {
        Instant start = calc(workCalendar(List.of(LocalDate.of(2026, 12, 21))))
            .subtractWorking(at(22, 9, 0), Duration.ofMinutes(60), CAL_ID);

        assertThat(start).isEqualTo(at(18, 17, 0));
    }
}
