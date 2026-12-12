package com.bank.cutplan.plan.domain;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 计划日历：定义「什么时候能干活」。
 *
 * <p>{@code dayMinutes} 是全局唯一口径（DD-5：一个「天」= 1440 分钟）。
 * 为什么把它放在日历上而不是做成常量：割接计划里常见「一天只算 8 小时产能」
 * 的算法约定，若写死 1440，展示为「3 天」的工期在排程里就变成 3×24 小时，
 * 用户看到的结果与直觉相差三倍，且没人能一眼看出是哪里错。
 *
 * <p>本类只做数据与校验；真正的「从某个时刻起推 N 分钟落在哪天」由
 * {@code CalendarCalculator} 负责，因为它还要处理节假日与跨零点。
 */
public class PlanCalendar {

    /** day_minutes 下限。低于 1 小时的"天"没有实务意义，多半是填错。 */
    public static final int MIN_DAY_MINUTES = 60;
    /** day_minutes 上限，即 24 小时。 */
    public static final int MAX_DAY_MINUTES = 1440;

    private Long id;
    private Long planId;
    private String calName;
    private int dayMinutes;
    private List<Integer> workWeek;
    private List<WorkPeriod> workPeriods;
    private List<LocalDate> holidays;

    protected PlanCalendar() {
        this.dayMinutes = MAX_DAY_MINUTES;
        this.workWeek = new ArrayList<>(List.of(1, 2, 3, 4, 5, 6, 7));
        this.workPeriods = new ArrayList<>();
        this.holidays = new ArrayList<>();
    }

    public static PlanCalendar create(Long planId, String name, int dayMinutes,
                                      List<Integer> workWeek, List<WorkPeriod> periods,
                                      List<LocalDate> holidays) {
        Objects.requireNonNull(planId, "planId");
        PlanCalendar c = new PlanCalendar();
        c.planId = planId;
        c.calName = requireName(name);
        c.changeDayMinutes(dayMinutes);
        c.changeWorkWeek(workWeek);
        c.changeWorkPeriods(periods);
        c.changeHolidays(holidays);
        return c;
    }

    /**
     * 默认 7×24 全天候日历。割接窗口常跨周末与夜间，
     * 默认给全天候比默认给 5×8 更安全：算多了只是排得紧，算少了会漏掉真实产能。
     */
    public static PlanCalendar continuous(Long planId, String name) {
        return create(planId, name, MAX_DAY_MINUTES,
            List.of(1, 2, 3, 4, 5, 6, 7),
            List.of(new WorkPeriod(java.time.LocalTime.MIN,
                java.time.LocalTime.of(23, 59))),
            List.of());
    }

    private static String requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new BusinessException(ErrorCode.E10001, "日历名称不能为空");
        }
        if (name.length() > 100) {
            throw new BusinessException(ErrorCode.E10001, "日历名称不能超过 100 字");
        }
        return name.trim();
    }

    public void rename(String name) {
        this.calName = requireName(name);
    }

    public void changeDayMinutes(int minutes) {
        if (minutes < MIN_DAY_MINUTES || minutes > MAX_DAY_MINUTES) {
            throw new BusinessException(ErrorCode.E10001,
                "一天折算分钟数必须在 " + MIN_DAY_MINUTES + "–" + MAX_DAY_MINUTES + " 之间");
        }
        this.dayMinutes = minutes;
    }

    /** 工作日集合，1=周一 … 7=周日（与 ISO-8601 一致）。 */
    public void changeWorkWeek(List<Integer> days) {
        if (days == null || days.isEmpty()) {
            throw new BusinessException(ErrorCode.E10001, "工作日不能为空，否则任何任务都排不出来");
        }
        for (Integer d : days) {
            if (d == null || d < 1 || d > 7) {
                throw new BusinessException(ErrorCode.E10001, "工作日取值必须在 1–7 之间");
            }
        }
        this.workWeek = new ArrayList<>(days);
        Collections.sort(this.workWeek);
    }

    /**
     * 设置每日工作时段。
     *
     * <p>重叠时段必须拒绝：两段 20:00–22:00 叠在一起，日产能会被算成 4 小时，
     * 而人只干 2 小时。这种错误不会报错，只会让排期慢慢偏掉，必须在录入时拦住。
     */
    public void changeWorkPeriods(List<WorkPeriod> periods) {
        if (periods == null || periods.isEmpty()) {
            throw new BusinessException(ErrorCode.E10001, "工作时段不能为空");
        }
        for (int i = 0; i < periods.size(); i++) {
            for (int j = i + 1; j < periods.size(); j++) {
                if (periods.get(i).overlaps(periods.get(j))) {
                    throw new BusinessException(ErrorCode.E10001,
                        "工作时段重叠：" + periods.get(i) + " 与 " + periods.get(j));
                }
            }
        }
        List<WorkPeriod> sorted = new ArrayList<>(periods);
        sorted.sort((a, b) -> a.start().compareTo(b.start()));
        this.workPeriods = sorted;
    }

    public void changeHolidays(List<LocalDate> days) {
        this.holidays = days == null ? new ArrayList<>() : new ArrayList<>(days);
    }

    /** 是否工作日（含节假日排除）。 */
    public boolean isWorkingDay(LocalDate date) {
        Objects.requireNonNull(date, "date");
        if (holidays.contains(date)) {
            return false;
        }
        return workWeek.contains(date.getDayOfWeek().getValue());
    }

    /** 单个工作日的工作分钟数合计。 */
    public int minutesPerWorkingDay() {
        return workPeriods.stream().mapToInt(WorkPeriod::minutes).sum();
    }

    /**
     * 日产能是否与 dayMinutes 自相矛盾。
     *
     * <p>不强制相等：dayMinutes 是"展示与换算口径"，workPeriods 是"实际可排时段"，
     * 放宽时段做缓冲是常见做法。但时段总长明显大于 dayMinutes 时要提示，
     * 否则工期换算与排程会互相打架。
     */
    public boolean isCapacityConsistent() {
        return minutesPerWorkingDay() <= dayMinutes;
    }

    public Long id() {
        return id;
    }

    public Long planId() {
        return planId;
    }

    public String calName() {
        return calName;
    }

    public int dayMinutes() {
        return dayMinutes;
    }

    public List<Integer> workWeek() {
        return Collections.unmodifiableList(workWeek);
    }

    public List<WorkPeriod> workPeriods() {
        return Collections.unmodifiableList(workPeriods);
    }

    public List<LocalDate> holidays() {
        return Collections.unmodifiableList(holidays);
    }

    public void restoreIdentity(Long id) {
        this.id = id;
    }
}