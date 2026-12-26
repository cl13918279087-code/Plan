package com.bank.cutplan.application.report;

import com.bank.cutplan.application.schedule.BaselineDiffService;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.model.BaselineDiff;
import com.bank.cutplan.schedule.domain.service.CalendarCalculator;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ClockSupport;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内置报告（需求 V2.0 · 4.21.1）。
 *
 * <p>四张报告都只读、都在同一个响应里给出**数字与明细**：只给数字的报告没人信
 * （4.21.1 原文），所以这里的每个计数都是对应明细表的大小，没有「另算一遍」的口径。
 *
 * <p>共同口径（与甘特/任务列表同向）：
 * <ul>
 *   <li>非活动任务（4.23）不进任何报告——它不占排程、不计工期，报出来就是假数；</li>
 *   <li>时间一律取计划时间（planTime），不取实际时间；</li>
 *   <li>「本周」按 {@link CalendarCalculator#DEFAULT_ZONE} 的自然周（周一 00:00 起）；</li>
 *   <li>未排期（planTime 为空）的任务在逾期/本周/关键三张里不出现，也不报 0。</li>
 * </ul>
 */
public class ReportService {

    /** 本周的自然周边界所用时区（与工作日历默认时区同源）。 */
    static final ZoneId ZONE = CalendarCalculator.DEFAULT_ZONE;

    /** 偏差看板只列前 10 条（4.21.1 ④）。 */
    static final int DEVIATION_TOP = 10;

    private final TaskRepository taskRepo;
    private final PlanRepository planRepo;
    private final BaselineDiffService baselineDiffService;

    public ReportService(TaskRepository taskRepo, PlanRepository planRepo,
                         BaselineDiffService baselineDiffService) {
        this.taskRepo = taskRepo;
        this.planRepo = planRepo;
        this.baselineDiffService = baselineDiffService;
    }

    // ------------------------------------------------------------------ ① 逾期

    /**
     * ① 逾期任务清单：计划完成已过而进度未 100%，按延误时长降序。
     *
     * <p>延误时长 = 现在 − 计划完成，按分钟向下取整（刚过 30 秒算 0 分钟，但仍在清单里，
     * 因为「已过」看的是时刻而不是整分钟）。
     */
    public OverdueReport overdue(long planId) {
        Instant now = ClockSupport.instant();
        List<OverdueRow> rows = new ArrayList<>();
        for (Task t : activeTasks(planId)) {
            TimeRange range = t.planTime();
            if (range == null || range.finish() == null || t.progress() >= 100) {
                continue;
            }
            if (!range.finish().isBefore(now)) {
                continue;
            }
            long delay = Duration.between(range.finish(), now).toMinutes();
            rows.add(new OverdueRow(t.id(), t.taskId().value(), wbs(t), t.name(),
                range.finish(), t.progress(), delay));
        }
        rows.sort(Comparator.comparingLong(OverdueRow::delayMinutes).reversed()
            .thenComparing(OverdueRow::taskPk));
        long total = 0;
        for (OverdueRow row : rows) {
            total += row.delayMinutes();
        }
        return new OverdueReport(rows.size(), total, rows);
    }

    /** 逾期清单。{@code count} 与 {@code totalDelayMinutes} 均由 {@code rows} 汇总而来。 */
    public record OverdueReport(int count, long totalDelayMinutes, List<OverdueRow> rows) {

        public OverdueReport {
            rows = List.copyOf(rows);
        }
    }

    /** 逾期明细行。 */
    public record OverdueRow(Long taskPk, String taskId, String wbsCode, String name,
                             Instant planFinish, int progress, long delayMinutes) {
    }

    // ------------------------------------------------------------------ ② 本周工作

    /**
     * ② 本周工作：本周开始、本周完成、本周里程碑（站会用）。
     *
     * <p>里程碑只进 {@code milestones}，不再重复计入 {@code starts}/{@code finishes}：
     * 里程碑的起止同刻，重复计会让站会清单里同一条任务出现三次。
     */
    public WeeklyReport weekly(long planId) {
        Instant now = ClockSupport.instant();
        LocalDate monday = now.atZone(ZONE).toLocalDate()
            .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        Instant weekStart = monday.atStartOfDay(ZONE).toInstant();
        Instant weekEnd = monday.plusWeeks(1).atStartOfDay(ZONE).toInstant();
        List<WeeklyRow> starts = new ArrayList<>();
        List<WeeklyRow> finishes = new ArrayList<>();
        List<WeeklyRow> milestones = new ArrayList<>();
        for (Task t : activeTasks(planId)) {
            TimeRange range = t.planTime();
            if (range == null || range.start() == null) {
                continue;
            }
            Instant start = range.start();
            Instant finish = range.finish() == null ? start : range.finish();
            if (t.isMilestone() && inWeek(finish, weekStart, weekEnd)) {
                milestones.add(weeklyRow(t, finish));
                continue;
            }
            if (inWeek(start, weekStart, weekEnd)) {
                starts.add(weeklyRow(t, start));
            }
            if (inWeek(finish, weekStart, weekEnd)) {
                finishes.add(weeklyRow(t, finish));
            }
        }
        starts.sort(WEEKLY_ORDER);
        finishes.sort(WEEKLY_ORDER);
        milestones.sort(WEEKLY_ORDER);
        return new WeeklyReport(weekStart, weekEnd, starts, finishes, milestones);
    }

    private static final Comparator<WeeklyRow> WEEKLY_ORDER =
        Comparator.comparing(WeeklyRow::time).thenComparing(WeeklyRow::taskPk);

    private static boolean inWeek(Instant at, Instant weekStart, Instant weekEnd) {
        return !at.isBefore(weekStart) && at.isBefore(weekEnd);
    }

    private static WeeklyRow weeklyRow(Task t, Instant time) {
        return new WeeklyRow(t.id(), t.taskId().value(), wbs(t), t.name(), time,
            t.progress(), t.isMilestone());
    }

    /** 本周工作：三张明细表，计数即表长（前端直接取表长，不另设 count 防对不上）。 */
    public record WeeklyReport(Instant weekStart, Instant weekEnd, List<WeeklyRow> starts,
                               List<WeeklyRow> finishes, List<WeeklyRow> milestones) {

        public WeeklyReport {
            starts = List.copyOf(starts);
            finishes = List.copyOf(finishes);
            milestones = List.copyOf(milestones);
        }
    }

    /** 本周工作明细行。{@code time} 是该行归属的时点（开始/完成/里程碑时刻）。 */
    public record WeeklyRow(Long taskPk, String taskId, String wbsCode, String name,
                            Instant time, int progress, boolean milestone) {
    }

    // ------------------------------------------------------------------ ③ 关键任务看板

    /**
     * ③ 关键任务看板：关键路径上的活动任务，按时差升序（时差为负的不可行任务排在前面）。
     *
     * <p>「是否关键」「总时差」只认落库的派生字段（4.13.2：重算时算好），不在查询时现算；
     * 时差为空（尚未重算）的行排在最后，不当 0 处理——把它当 0 会凭空多出一条关键任务。
     */
    public CriticalReport critical(long planId) {
        List<Task> tasks = activeTasks(planId);
        List<Long> pks = new ArrayList<>(tasks.size());
        for (Task t : tasks) {
            pks.add(t.id());
        }
        Map<Long, TaskRepository.ScheduleDerived> derived = new LinkedHashMap<>();
        for (TaskRepository.ScheduleDerived d : taskRepo.findScheduleDerived(pks)) {
            derived.put(d.taskPk(), d);
        }
        List<CriticalRow> rows = new ArrayList<>();
        for (Task t : tasks) {
            TaskRepository.ScheduleDerived d = derived.get(t.id());
            if (d == null || !d.critical()) {
                continue;
            }
            TimeRange range = t.planTime();
            rows.add(new CriticalRow(t.id(), t.taskId().value(), wbs(t), t.name(),
                range == null ? null : range.start(), range == null ? null : range.finish(),
                d.totalFloatMinutes()));
        }
        rows.sort(Comparator
            .comparing(CriticalRow::totalFloatMinutes,
                Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(CriticalRow::taskPk));
        return new CriticalReport(rows.size(), rows);
    }

    /** 关键任务看板。{@code count} 即 {@code rows} 的大小。 */
    public record CriticalReport(int count, List<CriticalRow> rows) {

        public CriticalReport {
            rows = List.copyOf(rows);
        }
    }

    /** 关键任务行。{@code totalFloatMinutes} 为空表示尚未重算（排在最后）。 */
    public record CriticalRow(Long taskPk, String taskId, String wbsCode, String name,
                              Instant planStart, Instant planFinish, Integer totalFloatMinutes) {
    }

    // ------------------------------------------------------------------ ④ 偏差看板

    /**
     * ④ 偏差看板：相对基线的整体偏差 + 完成偏差最大的前 10 条任务及其原因。
     *
     * <p>基线选择口径完全复用 {@link BaselineDiffService}（不传 baselineId 用当前生效基线，
     * 一条基线都没有时抛 E30222，不返回零偏差）。{@code affectedTaskPks} 是汇总数字
     * 「受影响 N 条」的穿透入口（完成偏差为正的任务）。
     *
     * <p>原因三分：{@code PROPAGATED} 只有上游传导、{@code SELF} 只有自身偏差、
     * {@code MIXED} 两者都有（自身的正偏差也在其中）、{@code NONE} 两者都非正
     * （例如提前完成，完成偏差为负——仍进得了前 10 只可能是全计划都没晚）。
     */
    public DeviationReport deviation(long planId, Long baselineId) {
        BaselineDiff diff = baselineDiffService.compare(planId, baselineId);
        List<Long> affectedPks = new ArrayList<>();
        List<DeviationRow> comparable = new ArrayList<>();
        for (BaselineDiff.TaskDeviation row : diff.tasks()) {
            BaselineDiff.Deviation dev = row.deviation();
            if (row.kind() != BaselineDiff.Kind.COMPARABLE || dev == null) {
                continue;
            }
            if (dev.finishMinutes() != null && dev.finishMinutes() > 0
                && row.taskPk() != null) {
                affectedPks.add(row.taskPk());
            }
            comparable.add(new DeviationRow(row.taskPk(), row.wbsCode(), row.name(),
                dev.finishMinutes(), dev.propagatedMinutes(), dev.selfMinutes(),
                reasonOf(dev)));
        }
        comparable.sort(Comparator
            .comparing(DeviationRow::finishMinutes, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(DeviationRow::taskPk, Comparator.nullsLast(Comparator.naturalOrder())));
        List<DeviationRow> top = comparable.size() > DEVIATION_TOP
            ? comparable.subList(0, DEVIATION_TOP) : comparable;
        return new DeviationReport(diff.baselineId(), diff.baselineNo(), diff.summary(),
            top, affectedPks);
    }

    private static DeviationReason reasonOf(BaselineDiff.Deviation dev) {
        boolean propagated = dev.propagatedMinutes() != null && dev.propagatedMinutes() > 0;
        boolean self = dev.selfMinutes() != null && dev.selfMinutes() > 0;
        if (propagated && self) {
            return DeviationReason.MIXED;
        }
        if (propagated) {
            return DeviationReason.PROPAGATED;
        }
        if (self) {
            return DeviationReason.SELF;
        }
        return DeviationReason.NONE;
    }

    /** 偏差原因（见 {@link #deviation} 的判定）。 */
    public enum DeviationReason {
        /** 只有上游传导的偏差（自身不大于 0）。 */
        PROPAGATED,
        /** 只有自身的偏差（上游没传导）。 */
        SELF,
        /** 传导与自身都有。 */
        MIXED,
        /** 两者都非正（提前或不变）。 */
        NONE
    }

    /** 偏差看板：整体汇总 + 前 10 条 + 受影响任务主键（汇总数字的穿透入口）。 */
    public record DeviationReport(Long baselineId, int baselineNo, BaselineDiff.Summary summary,
                                  List<DeviationRow> top, List<Long> affectedTaskPks) {

        public DeviationReport {
            top = List.copyOf(top);
            affectedTaskPks = List.copyOf(affectedTaskPks);
        }
    }

    /** 偏差明细行（分钟，正数=比基线晚）。 */
    public record DeviationRow(Long taskPk, String wbsCode, String name, Integer finishMinutes,
                               Integer propagatedMinutes, Integer selfMinutes,
                               DeviationReason reason) {
    }

    // ------------------------------------------------------------------

    private List<Task> activeTasks(long planId) {
        if (planRepo.findById(planId).isEmpty()) {
            throw new BusinessException(ErrorCode.E20002);
        }
        List<Task> out = new ArrayList<>();
        for (Task t : taskRepo.findByPlan(planId)) {
            if (t.active()) {
                out.add(t);
            }
        }
        return out;
    }

    private static String wbs(Task t) {
        return t.wbsCode() == null ? null : t.wbsCode().value();
    }
}
