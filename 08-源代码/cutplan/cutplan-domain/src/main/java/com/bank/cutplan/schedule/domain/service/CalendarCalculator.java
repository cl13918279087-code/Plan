package com.bank.cutplan.schedule.domain.service;

import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.WorkPeriod;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 按计划日历顺延时间与累加工时（T-S2-06）。
 *
 * <p>排程只在「工作日的工作时段」里推进；跨越午休、夜间、周末、节假日时，
 * 后续工作要顺延到下一个可用时段继续。用 {@code start + 时长} 直接加会算出
 * 「凌晨 3 点还在割接」这种现场根本执行不了的排期。
 *
 * <p>一律在计划时区下用 {@link ZonedDateTime} 推进，不用 {@link Instant} 加片：
 * 后者跨零点、跨时区改点时会把日历边界算错。
 */
public final class CalendarCalculator implements WorkingTimeCalculator {

    /** 计划时区。库里的 timestamptz 是绝对时刻，解读成哪一天必须固定一个时区。 */
    public static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Shanghai");

    /** 防守上限：连续 10 年排不出来，说明日历配错了（例如工作日与时段都空）。 */
    private static final int MAX_DAYS = 3660;

    private final Map<Long, PlanCalendar> calendars;
    private final PlanCalendar fallback;
    private final ZoneId zone;

    /**
     * @param calendars 计划 id → 日历；任务不带日历 id 时用 {@code fallback}
     */
    public CalendarCalculator(Map<Long, PlanCalendar> calendars, PlanCalendar fallback) {
        this(calendars, fallback, DEFAULT_ZONE);
    }

    public CalendarCalculator(Map<Long, PlanCalendar> calendars, PlanCalendar fallback, ZoneId zone) {
        Objects.requireNonNull(calendars, "calendars");
        this.calendars = new HashMap<>(calendars);
        this.fallback = Objects.requireNonNull(fallback, "fallback");
        this.zone = Objects.requireNonNull(zone, "zone");
    }

    /** 单一日历（大多数计划只有一个）的便捷构造。 */
    public static CalendarCalculator of(PlanCalendar calendar) {
        Objects.requireNonNull(calendar, "calendar");
        return new CalendarCalculator(Map.of(calendar.id(), calendar), calendar);
    }

    @Override
    public Instant alignStart(Instant candidate, Long calendarId) {
        Objects.requireNonNull(candidate, "candidate");
        PlanCalendar cal = resolve(calendarId);
        if (isAlwaysOn(cal)) {
            return candidate;
        }
        return firstWorkingMoment(cal, candidate.atZone(zone)).toInstant();
    }

    @Override
    public Instant addWorking(Instant start, Duration working, Long calendarId) {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(working, "working");
        if (working.isNegative() || working.isZero()) {
            return alignStart(start, calendarId);
        }
        PlanCalendar cal = resolve(calendarId);
        if (isAlwaysOn(cal)) {
            return start.plus(working);
        }

        long remaining = working.toMinutes();
        ZonedDateTime cursor = firstWorkingMoment(cal, start.atZone(zone));
        for (int guard = 0; remaining > 0; guard++) {
            if (guard > MAX_DAYS * cal.workPeriods().size()) {
                throw new BusinessException(ErrorCode.E10001,
                    "日历无法容纳该工期，请检查工作日与工作时段配置");
            }
            WorkPeriod period = periodAtOrAfter(cal, cursor);
            if (period == null) {
                cursor = startOfNextWorkingDay(cal, cursor.toLocalDate().plusDays(1));
                continue;
            }
            ZonedDateTime periodEnd = cursor.toLocalDate().atTime(period.end()).atZone(zone);
            long available = Duration.between(cursor, periodEnd).toMinutes();
            if (available > 0 && remaining <= available) {
                // 恰好在收工时刻完成是允许的：完成时间等于下班点，现场能接受
                return cursor.plusMinutes(remaining).toInstant();
            }
            remaining -= Math.max(available, 0);
            cursor = nextMoment(cal, periodEnd);
        }
        return cursor.toInstant();
    }

    @Override
    public Instant subtractWorking(Instant finish, Duration working, Long calendarId) {
        Objects.requireNonNull(finish, "finish");
        Objects.requireNonNull(working, "working");
        if (working.isNegative() || working.isZero()) {
            return alignStart(finish, calendarId);
        }
        PlanCalendar cal = resolve(calendarId);
        if (isAlwaysOn(cal)) {
            return finish.minus(working);
        }

        long remaining = working.toMinutes();
        ZonedDateTime cursor = lastWorkingMoment(cal, finish.atZone(zone));
        for (int guard = 0; remaining > 0; guard++) {
            if (guard > MAX_DAYS * cal.workPeriods().size()) {
                throw new BusinessException(ErrorCode.E10001,
                    "日历无法容纳该工期，请检查工作日与工作时段配置");
            }
            WorkPeriod period = periodAtOrBefore(cal, cursor);
            if (period == null) {
                cursor = endOfPrevWorkingDay(cal, cursor.toLocalDate().minusDays(1));
                continue;
            }
            ZonedDateTime periodStart = cursor.toLocalDate().atTime(period.start()).atZone(zone);
            long available = Duration.between(periodStart, cursor).toMinutes();
            if (available > 0 && remaining <= available) {
                return cursor.minusMinutes(remaining).toInstant();
            }
            remaining -= Math.max(available, 0);
            cursor = prevMoment(cal, periodStart);
        }
        return cursor.toInstant();
    }

    @Override
    public long workingMinutesBetween(Instant from, Instant to, Long calendarId) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (!to.isAfter(from)) {
            return 0;
        }
        PlanCalendar cal = resolve(calendarId);
        if (isAlwaysOn(cal)) {
            return Duration.between(from, to).toMinutes();
        }
        ZonedDateTime begin = from.atZone(zone);
        ZonedDateTime end = to.atZone(zone);
        long total = 0;
        LocalDate lastDate = end.toLocalDate();
        LocalDate date = begin.toLocalDate();
        for (int guard = 0; !date.isAfter(lastDate); guard++) {
            if (guard > MAX_DAYS) {
                throw new BusinessException(ErrorCode.E10001, "日历区间过长，无法统计工作分钟");
            }
            if (cal.isWorkingDay(date)) {
                for (WorkPeriod p : cal.workPeriods()) {
                    ZonedDateTime periodStart = date.atTime(p.start()).atZone(zone);
                    ZonedDateTime periodEnd = date.atTime(p.end()).atZone(zone);
                    ZonedDateTime lo = periodStart.isBefore(begin) ? begin : periodStart;
                    ZonedDateTime hi = periodEnd.isAfter(end) ? end : periodEnd;
                    if (hi.isAfter(lo)) {
                        total += Duration.between(lo, hi).toMinutes();
                    }
                }
            }
            date = date.plusDays(1);
        }
        return total;
    }

    /**
     * 区间内被日历挡掉的整天：{@code isWorkingDay=false} 的自然日。
     *
     * <p>按计划时区逐日判定，不用 UTC 日期：跨零点时差 8 小时，用 UTC 会把「周日」看错成「周六」，
     * 非工作日清单就会指错一天。7×24 全天候日历直接返空表（无需逐日扫）。
     */
    @Override
    public List<LocalDate> nonWorkingDatesBetween(Instant from, Instant to, Long calendarId) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (!to.isAfter(from)) {
            return List.of();
        }
        PlanCalendar cal = resolve(calendarId);
        if (isAlwaysOn(cal)) {
            return List.of();
        }
        LocalDate last = to.atZone(zone).toLocalDate();
        List<LocalDate> hits = new ArrayList<>();
        LocalDate date = from.atZone(zone).toLocalDate();
        for (int guard = 0; !date.isAfter(last); guard++) {
            if (guard > MAX_DAYS) {
                throw new BusinessException(ErrorCode.E10001, "日历区间过长，无法统计非工作日");
            }
            if (!cal.isWorkingDay(date)) {
                hits.add(date);
            }
            date = date.plusDays(1);
        }
        return List.copyOf(hits);
    }

    /** 不晚于 moment 的最近可工作时刻：已在上工时原样返回，否则退到上一段收工时刻。 */
    private ZonedDateTime lastWorkingMoment(PlanCalendar cal, ZonedDateTime moment) {
        LocalDate date = moment.toLocalDate();
        LocalTime time = moment.toLocalTime();
        for (int i = 0; i <= MAX_DAYS; i++) {
            if (cal.isWorkingDay(date)) {
                WorkPeriod period = periodAtOrBefore(cal, date.atTime(time).atZone(zone));
                if (period != null) {
                    return time.isAfter(period.end())
                        ? date.atTime(period.end()).atZone(zone)
                        : date.atTime(time).atZone(zone);
                }
            }
            date = date.minusDays(1);
            time = LocalTime.MAX;
        }
        throw new BusinessException(ErrorCode.E10001, "日历没有可用工作时段，排程无法推进");
    }

    /** 上一个工作日最后一段的收工时刻；找不到就抛（日历配错，不能静默兜底）。 */
    private ZonedDateTime endOfPrevWorkingDay(PlanCalendar cal, LocalDate from) {
        LocalDate date = from;
        for (int i = 0; i <= MAX_DAYS; i++) {
            if (cal.isWorkingDay(date)) {
                List<WorkPeriod> periods = cal.workPeriods();
                return date.atTime(periods.get(periods.size() - 1).end()).atZone(zone);
            }
            date = date.minusDays(1);
        }
        throw new BusinessException(ErrorCode.E10001, "日历没有可用工作日，排程无法推进");
    }

    /** cursor 所在或之前最近的工作时段；当天没有了返回 null。 */
    private static WorkPeriod periodAtOrBefore(PlanCalendar cal, ZonedDateTime cursor) {
        LocalTime time = cursor.toLocalTime();
        WorkPeriod hit = null;
        for (WorkPeriod p : cal.workPeriods()) {
            if (time.isBefore(p.start())) {
                break;
            }
            hit = p;
        }
        return hit;
    }

    /** 时段开始前的上一个可收尾时刻：同日上一段，否则上一个工作日末段。 */
    private ZonedDateTime prevMoment(PlanCalendar cal, ZonedDateTime periodStart) {
        ZonedDateTime sameDay = prevPeriodEnd(cal, periodStart.toLocalDate(), periodStart.toLocalTime());
        if (sameDay != null) {
            return sameDay;
        }
        return endOfPrevWorkingDay(cal, periodStart.toLocalDate().minusDays(1));
    }

    /** 该日 before 之前结束的最近一段的收工时刻；当天没有返回 null。 */
    private ZonedDateTime prevPeriodEnd(PlanCalendar cal, LocalDate date, LocalTime before) {
        LocalTime hit = null;
        for (WorkPeriod p : cal.workPeriods()) {
            if (p.end().isAfter(before)) {
                break;
            }
            hit = p.end();
        }
        return hit == null ? null : date.atTime(hit).atZone(zone);
    }

    /** 时段结束后的下一个可开工时刻：同日下一段，否则下一个工作日首段。 */
    private ZonedDateTime nextMoment(PlanCalendar cal, ZonedDateTime periodEnd) {
        ZonedDateTime sameDay = nextPeriodStart(cal, periodEnd.toLocalDate(), periodEnd.toLocalTime());
        if (sameDay != null) {
            return sameDay;
        }
        return startOfNextWorkingDay(cal, periodEnd.toLocalDate().plusDays(1));
    }

    /** 该日的首个工作时段开始时刻（未做工作日判断）。 */
    private ZonedDateTime firstPeriodStart(PlanCalendar cal, LocalDate date) {
        return date.atTime(cal.workPeriods().get(0).start()).atZone(zone);
    }

    /** 下一个工作日的第一段开始；找不到就抛（日历配错，不能静默兜底）。 */
    private ZonedDateTime startOfNextWorkingDay(PlanCalendar cal, LocalDate from) {
        LocalDate date = from;
        for (int i = 0; i <= MAX_DAYS; i++) {
            if (cal.isWorkingDay(date)) {
                return firstPeriodStart(cal, date);
            }
            date = date.plusDays(1);
        }
        throw new BusinessException(ErrorCode.E10001, "日历没有可用工作日，排程无法推进");
    }

    /** 工作日内的首个可用时刻：已在上工时原样返回，未开工则取下一段开始。 */
    private ZonedDateTime firstWorkingMoment(PlanCalendar cal, ZonedDateTime moment) {
        LocalDate date = moment.toLocalDate();
        LocalTime time = moment.toLocalTime();
        for (int i = 0; i <= MAX_DAYS; i++) {
            if (cal.isWorkingDay(date)) {
                LocalTime hit = firstAvailableTime(cal, time);
                if (hit != null) {
                    return date.atTime(hit).atZone(zone);
                }
            }
            date = date.plusDays(1);
            time = LocalTime.MIN;
        }
        throw new BusinessException(ErrorCode.E10001, "日历没有可用工作时段，排程无法推进");
    }

    /** 当日 time 之后（含）最近的可开工时刻；当天已收工返回 null。 */
    private static LocalTime firstAvailableTime(PlanCalendar cal, LocalTime time) {
        for (WorkPeriod p : cal.workPeriods()) {
            if (!time.isBefore(p.end())) {
                continue;
            }
            return time.isBefore(p.start()) ? p.start() : time;
        }
        return null;
    }

    /** cursor 所在或其后最近的工作时段；当天没有了返回 null。 */
    private WorkPeriod periodAtOrAfter(PlanCalendar cal, ZonedDateTime cursor) {
        LocalTime time = cursor.toLocalTime();
        for (WorkPeriod p : cal.workPeriods()) {
            if (time.isBefore(p.end())) {
                return p;
            }
        }
        return null;
    }

    private ZonedDateTime nextPeriodStart(PlanCalendar cal, LocalDate date, LocalTime after) {
        for (WorkPeriod p : cal.workPeriods()) {
            if (!p.start().isBefore(after)) {
                return date.atTime(p.start()).atZone(zone);
            }
        }
        return null;
    }

    private PlanCalendar resolve(Long calendarId) {
        if (calendarId == null) {
            return fallback;
        }
        return calendars.getOrDefault(calendarId, fallback);
    }

    /**
     * 是否等价于 7×24 全天候。
     *
     * <p>{@link PlanCalendar#continuous} 的时段是 00:00–23:59（{@code LocalTime} 表达不了 24:00），
     * 直接按半开区间算每天会少一分钟，累计到几百天就偏差一小时。识别成全天候后
     * 走纯加法，与 {@link WorkingTimeCalculator#continuous()} 结果一致。
     */
    private static boolean isAlwaysOn(PlanCalendar cal) {
        if (cal.workWeek().size() != 7 || !cal.holidays().isEmpty()) {
            return false;
        }
        List<WorkPeriod> periods = cal.workPeriods();
        return periods.size() == 1
            && periods.get(0).start().equals(LocalTime.MIN)
            && !periods.get(0).end().isBefore(LocalTime.of(23, 59));
    }
}
