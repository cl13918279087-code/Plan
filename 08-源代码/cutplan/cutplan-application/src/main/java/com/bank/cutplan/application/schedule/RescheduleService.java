package com.bank.cutplan.application.schedule;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.model.ChangeField;
import com.bank.cutplan.schedule.domain.model.SchedulePreview;
import com.bank.cutplan.schedule.domain.model.SchedulePreview.PreviewItem;
import com.bank.cutplan.schedule.domain.model.ScheduleResult;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.TaskShift;
import com.bank.cutplan.schedule.domain.repository.PreviewStore;
import com.bank.cutplan.schedule.domain.service.CalendarCalculator;
import com.bank.cutplan.schedule.domain.service.ConstraintPolicy;
import com.bank.cutplan.schedule.domain.service.ConstraintResolver;
import com.bank.cutplan.schedule.domain.service.DependencyGraph;
import com.bank.cutplan.schedule.domain.service.Scheduler;
import com.bank.cutplan.schedule.domain.service.TopoSort;
import com.bank.cutplan.schedule.domain.service.WorkingTimeCalculator;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 重算服务（T-S2-09 预览 / T-S2-10 应用）。
 *
 * <p>三阶段模型（设计 §5.6.1）：预览不落库 → 应用才落库 → 撤销反向写回。
 * 本类当前实现第一阶段：{@link #preview} 只算不写，写库的 {@code apply} 在 T-S2-10 补上。
 *
 * <p>预览的落点是服务端令牌：5000 任务的变更集可能有上千项，回传给前端体积大且可被篡改；
 * 放服务端还能天然实现「5 分钟未确认自动失效」（{@code preview.ttl-seconds=300}）。
 *
 * <p>计算与落库严格分离：{@link Scheduler} 是纯计算，不碰数据库；
 * 本类负责取数、算、组装预览、写令牌，一样都不落库。
 */
public class RescheduleService {

    /** 令牌用途前缀，含计划维度，避免不同计划的令牌互相顶掉。 */
    private static final String PREVIEW_SCOPE_PREFIX = "preview:";

    /** 令牌前缀，便于日志与前端识别令牌类型。 */
    private static final String TOKEN_PREFIX = "pv_";

    /** 令牌随机部分长度（十六进制字符）。 */
    private static final int TOKEN_RANDOM_LENGTH = 16;

    private final TaskRepository taskRepo;
    private final DependencyRepository depRepo;
    private final PlanRepository planRepo;
    private final PlanCalendarRepository calendarRepo;
    private final PreviewStore previewStore;
    private final TopoOrderCache topoCache;
    private final java.time.Duration previewTtl;

    public RescheduleService(TaskRepository taskRepo, DependencyRepository depRepo,
                              PlanRepository planRepo, PlanCalendarRepository calendarRepo,
                              PreviewStore previewStore, TopoOrderCache topoCache,
                              java.time.Duration previewTtl) {
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
        this.depRepo = Objects.requireNonNull(depRepo, "depRepo");
        this.planRepo = Objects.requireNonNull(planRepo, "planRepo");
        this.calendarRepo = Objects.requireNonNull(calendarRepo, "calendarRepo");
        this.previewStore = Objects.requireNonNull(previewStore, "previewStore");
        this.topoCache = Objects.requireNonNull(topoCache, "topoCache");
        this.previewTtl = Objects.requireNonNull(previewTtl, "previewTtl");
    }

    /**
     * 重算预览（A-10）。只算不落库。
     *
     * @param planId     计划主键
     * @param seeds      变更种子；至少一个
     * @param cause      变更成因，写进预览与后续的变更集
     * @param operatorId 操作人；本期只用于审计留痕的完整性
     * @return 预览结果，含 5 分钟有效的令牌
     */
    public PreviewResult preview(Long planId, List<SeedChange> seeds, ChangeCause cause,
                                 Long operatorId) {
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(seeds, "seeds");
        Objects.requireNonNull(cause, "cause");
        if (seeds.isEmpty()) {
            throw new BusinessException(ErrorCode.E10001, "重算预览至少需要一个变更种子");
        }

        Plan plan = loadEditablePlan(planId);
        Map<Long, Task> tasks = loadTasks(planId);
        List<Dependency> deps = depRepo.findByPlan(planId);

        WorkingTimeCalculator clock = buildClock(plan);
        ConstraintPolicy constraints = new ConstraintResolver(clock);

        List<SeedDiff> seedDiffs = applySeeds(tasks, seeds, cause, clock);

        DependencyGraph graph = DependencyGraph.build(tasks.keySet(), deps);
        TopoSort.TopoOrder order = topoCache.get(planId, plan.planVersion(),
            () -> TopoSort.of(graph));

        Scheduler scheduler = new Scheduler(clock, constraints);
        ScheduleResult result = scheduler.forwardPass(order, graph, tasks, deps,
            seedPks(seedDiffs), plan.cutoverWindow().start());

        SchedulePreview preview = buildPreview(planId, cause, seedDiffs, result, tasks);
        String token = newToken();
        previewStore.put(scopeOf(planId), token, preview, previewTtl);
        return toResult(token, preview);
    }

    // ------------------------------------------------------------------
    // 取数
    // ------------------------------------------------------------------

    private Plan loadEditablePlan(Long planId) {
        Plan plan = planRepo.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        plan.ensureStructuralChangeAllowed();
        return plan;
    }

    private Map<Long, Task> loadTasks(Long planId) {
        Map<Long, Task> tasks = new LinkedHashMap<>();
        for (Task task : taskRepo.findByPlan(planId)) {
            tasks.put(task.id(), task);
        }
        return tasks;
    }

    /**
     * 构造工作日历。
     *
     * <p>计划没配日历时退回 7×24：此时「120 分钟」就是 120 分钟的自然时间，
     * 排出来的结果至少是自洽的；配错了日历才会出现「排出来的时间跨度大于工期」的怪事。
     */
    private WorkingTimeCalculator buildClock(Plan plan) {
        Map<Long, PlanCalendar> calendars = new LinkedHashMap<>();
        for (PlanCalendar calendar : calendarRepo.findByPlan(plan.id())) {
            calendars.put(calendar.id(), calendar);
        }
        PlanCalendar fallback = plan.calendarId() == null
            ? null : calendars.get(plan.calendarId());
        if (fallback == null && plan.calendarId() != null) {
            fallback = calendarRepo.findById(plan.calendarId()).orElse(null);
        }
        if (fallback == null) {
            fallback = PlanCalendar.continuous(plan.id(), "默认 7×24");
        }
        return new CalendarCalculator(calendars, fallback);
    }

    // ------------------------------------------------------------------
    // 种子编辑
    // ------------------------------------------------------------------

    /**
     * 把种子的拟改值落到内存副本上，原对象保持只读。
     *
     * <p>副本是必须的：原对象一旦被改，「变更前」的值就没了，撤销无从下手；
     * 仓储若缓存了实例（内存替身就是如此），试算结果还会污染下一次读取。
     */
    private List<SeedDiff> applySeeds(Map<Long, Task> tasks, List<SeedChange> seeds,
                                      ChangeCause cause, WorkingTimeCalculator clock) {
        List<SeedDiff> diffs = new ArrayList<>();
        for (SeedChange seed : seeds) {
            Task original = tasks.get(seed.taskPk());
            if (original == null) {
                throw new BusinessException(ErrorCode.E30222, "任务不存在：" + seed.taskPk());
            }
            Task effective = original.copy();
            applyProposedTime(effective, seed, cause);
            applyProposedDuration(effective, seed, cause, clock);
            tasks.put(seed.taskPk(), effective);
            diffs.add(new SeedDiff(seed.taskPk(), original.taskId().value(),
                original.planTime(), effective.planTime(),
                minutesOf(original), minutesOf(effective)));
        }
        return diffs;
    }

    private void applyProposedTime(Task effective, SeedChange seed, ChangeCause cause) {
        if (seed.hasProposedTime()) {
            effective.applySchedule(TimeRange.of(seed.planStart(), seed.planFinish()), cause);
        }
    }

    /**
     * 拟改工期时，完成时刻要按工作日历重算。
     *
     * <p>只用自然时长（{@code finish = start + duration}）在有午休的日历下会算错：
     * 120 分钟的工时若跨过午休，自然时长是 12:00–12:00 之后的某个点，
     * 实际应该落在 13:00 之后。
     */
    private void applyProposedDuration(Task effective, SeedChange seed, ChangeCause cause,
                                       WorkingTimeCalculator clock) {
        if (!seed.hasProposedDuration()) {
            return;
        }
        TimeRange current = effective.planTime();
        if (current != null) {
            Instant finish = clock.addWorking(current.start(),
                java.time.Duration.ofMinutes(seed.durationMinutes()), effective.calendarId());
            effective.applySchedule(TimeRange.of(current.start(), finish), cause);
        }
        effective.changeDuration(Duration.of(seed.durationMinutes(), DurationUnit.MINUTE),
            DurationUnit.MINUTE);
    }

    private static Integer minutesOf(Task task) {
        return task.duration() == null ? null : task.duration().minutes();
    }

    private static List<Long> seedPks(List<SeedDiff> diffs) {
        List<Long> pks = new ArrayList<>(diffs.size());
        for (SeedDiff diff : diffs) {
            pks.add(diff.taskPk());
        }
        return pks;
    }

    // ------------------------------------------------------------------
    // 组装预览
    // ------------------------------------------------------------------

    private SchedulePreview buildPreview(Long planId, ChangeCause cause, List<SeedDiff> seedDiffs,
                                         ScheduleResult result, Map<Long, Task> tasks) {
        List<PreviewItem> items = new ArrayList<>();
        for (SeedDiff diff : seedDiffs) {
            addTimeItems(items, diff);
            addDurationItem(items, diff);
        }
        for (TaskShift shift : result.changes()) {
            addShiftItems(items, shift, tasks.get(shift.taskPk()));
        }
        Map<Long, Integer> baseVersions = new LinkedHashMap<>();
        for (PreviewItem item : items) {
            Task task = tasks.get(item.taskPk());
            if (task != null) {
                baseVersions.put(item.taskPk(), task.version());
            }
        }
        return new SchedulePreview(planId, cause, items, result.conflicts(), result.warnings(),
            baseVersions, Instant.now());
    }

    /** 种子自身的变化：改了什么就是什么，before 取原对象。 */
    private void addTimeItems(List<PreviewItem> out, SeedDiff diff) {
        Instant beforeStart = diff.before() == null ? null : diff.before().start();
        Instant beforeFinish = diff.before() == null ? null : diff.before().finish();
        Instant afterStart = diff.after() == null ? null : diff.after().start();
        Instant afterFinish = diff.after() == null ? null : diff.after().finish();
        if (!Objects.equals(beforeStart, afterStart)) {
            out.add(new PreviewItem(diff.taskPk(), diff.taskId(), ChangeField.PLAN_START,
                text(beforeStart), text(afterStart)));
        }
        if (!Objects.equals(beforeFinish, afterFinish)) {
            out.add(new PreviewItem(diff.taskPk(), diff.taskId(), ChangeField.PLAN_FINISH,
                text(beforeFinish), text(afterFinish)));
        }
    }

    /**
     * 工期项只在工期字段真的变了时才有。
     *
     * <p>级联重算从不改工期（{@link Task#applySchedule} 只挪时间），
     * 所以下游任务不会有工期项；只有人工改了工期的种子才有。
     */
    private void addDurationItem(List<PreviewItem> out, SeedDiff diff) {
        if (Objects.equals(diff.beforeDuration(), diff.afterDuration())) {
            return;
        }
        out.add(new PreviewItem(diff.taskPk(), diff.taskId(), ChangeField.DURATION_MINUTES,
            diff.beforeDuration() == null ? null : String.valueOf(diff.beforeDuration()),
            diff.afterDuration() == null ? null : String.valueOf(diff.afterDuration())));
    }

    /** 下游级联的变化：只有时间，工期不变。 */
    private void addShiftItems(List<PreviewItem> out, TaskShift shift, Task task) {
        String taskId = task == null ? null : task.taskId().value();
        Instant beforeStart = shift.before() == null ? null : shift.before().start();
        Instant beforeFinish = shift.before() == null ? null : shift.before().finish();
        if (!Objects.equals(beforeStart, shift.after().start())) {
            out.add(new PreviewItem(shift.taskPk(), taskId, ChangeField.PLAN_START,
                text(beforeStart), text(shift.after().start())));
        }
        if (!Objects.equals(beforeFinish, shift.after().finish())) {
            out.add(new PreviewItem(shift.taskPk(), taskId, ChangeField.PLAN_FINISH,
                text(beforeFinish), text(shift.after().finish())));
        }
    }

    private static String text(Instant instant) {
        return instant == null ? null : instant.toString();
    }

    private PreviewResult toResult(String token, SchedulePreview preview) {
        PreviewResult.PreviewSummary summary = new PreviewResult.PreviewSummary(
            preview.changedTaskCount(), preview.conflicts().size(),
            preview.totalDurationDeltaMinutes());
        return new PreviewResult(token, (int) previewTtl.toSeconds(), summary,
            preview.items(), preview.conflicts(), preview.warnings());
    }

    // ------------------------------------------------------------------
    // 令牌
    // ------------------------------------------------------------------

    private static String newToken() {
        String random = UUID.randomUUID().toString().replace("-", "");
        return TOKEN_PREFIX + random.substring(0, TOKEN_RANDOM_LENGTH);
    }

    private static String scopeOf(Long planId) {
        return PREVIEW_SCOPE_PREFIX + planId;
    }

    /** 种子改动前后的对照。 */
    private record SeedDiff(Long taskPk, String taskId, TimeRange before, TimeRange after,
                            Integer beforeDuration, Integer afterDuration) {
    }
}
