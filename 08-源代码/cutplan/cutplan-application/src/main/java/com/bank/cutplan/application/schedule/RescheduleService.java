package com.bank.cutplan.application.schedule;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.model.ChangeField;
import com.bank.cutplan.schedule.domain.model.ChangeItem;
import com.bank.cutplan.schedule.domain.model.ChangeSet;
import com.bank.cutplan.schedule.domain.model.SchedulePreview;
import com.bank.cutplan.schedule.domain.model.PreviewItem;
import com.bank.cutplan.schedule.domain.model.ScheduleMetrics;
import com.bank.cutplan.schedule.domain.model.ScheduleResult;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.TaskShift;
import com.bank.cutplan.schedule.domain.repository.ChangeSetRepository;
import com.bank.cutplan.schedule.domain.repository.PreviewStore;
import com.bank.cutplan.schedule.domain.service.ConstraintPolicy;
import com.bank.cutplan.schedule.domain.service.ConstraintResolver;
import com.bank.cutplan.schedule.domain.service.DependencyGraph;
import com.bank.cutplan.schedule.domain.service.Scheduler;
import com.bank.cutplan.schedule.domain.service.TopoSort;
import com.bank.cutplan.schedule.domain.service.WorkingTimeCalculator;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditAction;
import com.bank.cutplan.shared.audit.AuditEntry;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.ScheduleUpdate;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;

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
    private final ChangeSetRepository changeSetRepo;
    private final AuditLogRepository auditLog;
    private final PreviewStore<SchedulePreview> previewStore;
    private final TopoOrderCache topoCache;
    private final ScheduleMetricsRecorder metricsRecorder;
    private final DerivedFieldRefresher derivedRefresher;
    private final java.time.Duration previewTtl;

    public RescheduleService(ReschedulePorts ports, TopoOrderCache topoCache,
                              ScheduleMetricsRecorder metricsRecorder,
                              java.time.Duration previewTtl) {
        this.taskRepo = ports.taskRepo();
        this.depRepo = ports.depRepo();
        this.planRepo = ports.planRepo();
        this.calendarRepo = ports.calendarRepo();
        this.changeSetRepo = ports.changeSetRepo();
        this.auditLog = ports.auditLog();
        this.previewStore = ports.previewStore();
        this.topoCache = Objects.requireNonNull(topoCache, "topoCache");
        this.metricsRecorder = Objects.requireNonNull(metricsRecorder, "metricsRecorder");
        this.derivedRefresher = new DerivedFieldRefresher(taskRepo, depRepo, planRepo, calendarRepo);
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
        long beginNs = System.nanoTime();

        Plan plan = loadEditablePlan(planId);
        Map<Long, Task> tasks = loadTasks(planId);
        List<Dependency> deps = depRepo.findByPlan(planId);

        WorkingTimeCalculator clock = buildClock(plan);
        ConstraintPolicy constraints = new ConstraintResolver(clock);

        SeedEdit seedEdit = applySeeds(tasks, seeds, cause, clock, successorsOf(deps));
        List<SeedDiff> seedDiffs = seedEdit.diffs();

        DependencyGraph graph = DependencyGraph.build(tasks.keySet(), deps);
        long topoBeginNs = System.nanoTime();
        TopoSort.TopoOrder order = topoCache.get(planId, plan.planVersion(),
            () -> TopoSort.of(graph));
        long topoMs = (System.nanoTime() - topoBeginNs) / 1_000_000;

        Scheduler scheduler = new Scheduler(clock, constraints);
        ScheduleResult result = scheduler.forwardPass(order, graph, tasks, deps,
            seedPks(seedDiffs), plan.cutoverWindow().start(), seedEdit.degraded());

        long serializeBeginNs = System.nanoTime();
        SchedulePreview preview = buildPreview(planId, cause, seedDiffs, result, tasks,
            seedEdit.degraded());
        String token = newToken();
        previewStore.put(scopeOf(planId), token, preview, previewTtl);
        long serializeMs = (System.nanoTime() - serializeBeginNs) / 1_000_000;

        ScheduleMetrics metrics = new ScheduleMetrics(result.closureMs(), topoMs,
            result.forwardMs(), serializeMs, (System.nanoTime() - beginNs) / 1_000_000);
        metricsRecorder.record(planId, metrics, result.closureSize(),
            preview.changedTaskCount());
        return toResult(token, preview, metrics);
    }

    /**
     * 应用预览结果（A-11）：校验版本 → 批量写回 → 记变更集与审计。
     *
     * <p>三步的顺序不能换：
     * <ol>
     *   <li>取回令牌（取出即失效，同一个令牌不能提交两次）</li>
     *   <li>逐条比对版本——先比对再写，才能「早失败」，不在库里写下半截数据</li>
     *   <li>单事务写入并生成变更集</li>
     * </ol>
     *
     * <p>版本漂移（预览之后有人改过同一批任务）时抛 409，事务整体回滚：
     * 「要么全改，要么不改」是需求反复强调的原子性，重算批量写最忌讳改一半。
     *
     * @param planId           计划主键
     * @param previewToken     预览令牌
     * @param acceptConflicts  存在冲突时是否仍然应用（前端「我知道冲突，仍然生效」）
     * @param operatorId       操作人
     */
    @Transactional(rollbackFor = Exception.class, timeout = 10)
    public ApplyResult apply(Long planId, String previewToken, boolean acceptConflicts,
                             Long operatorId) {
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(previewToken, "previewToken");
        if (operatorId == null || operatorId <= 0) {
            throw new BusinessException(ErrorCode.E10001, "操作人不能为空");
        }
        Plan plan = loadEditablePlan(planId);

        SchedulePreview preview = previewStore.take(scopeOf(planId), previewToken)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30410));
        if (!preview.conflicts().isEmpty() && !acceptConflicts) {
            throw new BusinessException(ErrorCode.E30413);
        }

        Map<Long, Task> current = loadAffectedTasks(preview);
        assertVersionsUnchanged(preview, current);
        // 版本快照必须在写库之前取：批量写回会把版本推进一格，而仓储若缓存了实例
        // （内存替身就是如此），写后同一个对象上读到的已经是新版本，再加一就多算了一格
        Map<Long, Integer> afterVersions = versionsAfterWrite(preview, current);

        List<ScheduleUpdate> updates = buildUpdates(preview, current);
        if (!updates.isEmpty()) {
            int affected = taskRepo.updateScheduleBatch(updates, operatorId);
            if (affected != updates.size()) {
                // 库里的版本已经不是预览那会儿的了：有人在这期间改过，整批回滚
                throw new BusinessException(ErrorCode.E30220);
            }
        }

        if (!preview.normalizedTaskPks().isEmpty()) {
            // 决策②-1 归一落库（S-13e2b2）：只写被归一的种子行，同批其他行的来源不动
            taskRepo.normalizeTimeSource(preview.normalizedTaskPks(), operatorId);
        }

        refreshDerived(plan, operatorId);

        ChangeSet changeSet = buildChangeSet(planId, preview, afterVersions, operatorId);
        changeSetRepo.save(changeSet);
        auditLog.write(buildAudit(planId, changeSet, preview, operatorId));

        return new ApplyResult(changeSet.id(), changeSet.summary(),
            preview.changedTaskCount(), changeSet.itemCount());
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

    /** 一次性把受影响的当前状态读出来（版本校验要在写之前一次性做完）。 */
    private Map<Long, Task> loadAffectedTasks(SchedulePreview preview) {
        Map<Long, Task> tasks = new LinkedHashMap<>();
        for (Task task : taskRepo.findByIds(preview.affectedTaskPks())) {
            tasks.put(task.id(), task);
        }
        return tasks;
    }

    /** 构造工作日历（实现见 {@link DerivedFieldRefresher#buildClock}，撤销路径共用）。 */
    private WorkingTimeCalculator buildClock(Plan plan) {
        return DerivedFieldRefresher.buildClock(plan, calendarRepo);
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
    private SeedEdit applySeeds(Map<Long, Task> tasks, List<SeedChange> seeds,
                                ChangeCause cause, WorkingTimeCalculator clock,
                                Set<Long> withIncoming) {
        List<SeedDiff> diffs = new ArrayList<>();
        List<Long> degraded = new ArrayList<>();
        for (SeedChange seed : seeds) {
            Task original = tasks.get(seed.taskPk());
            if (original == null) {
                throw new BusinessException(ErrorCode.E30222, "任务不存在：" + seed.taskPk());
            }
            Task effective = original.copy();
            if (degradesToDerived(seed, original, withIncoming)) {
                degradeToDerived(effective);
                degraded.add(seed.taskPk());
            } else {
                applyProposedTime(effective, seed, cause);
            }
            applyProposedDuration(effective, seed, cause, clock);
            tasks.put(seed.taskPk(), effective);
            diffs.add(new SeedDiff(seed.taskPk(), original.taskId().value(),
                original.planTime(), effective.planTime(),
                minutesOf(original), minutesOf(effective)));
        }
        return new SeedEdit(diffs, degraded);
    }

    /**
     * 决策②-1（2026-12-28，方案 B）：有入边 + 种子带时间 → 静默归一，前置任务优先。
     *
     * <p>不改拒绝路线（E30230），也不改锁定任务（锁定是「重算跳过」的独立语义）
     * 与非活动任务（4.23：不进正推，不动一个字节）。
     */
    private static boolean degradesToDerived(SeedChange seed, Task original,
                                             Set<Long> withIncoming) {
        return seed.hasProposedTime() && withIncoming.contains(seed.taskPk())
            && !original.isTimeLocked() && original.active();
    }

    /**
     * 把人工时间降级为推算值：退掉 MANUAL 标记，并把钉住那一瞬的 MSO 约束清成 ASAP。
     *
     * <p>不清 MSO 的话，降级只是换了个标签：约束仍把时间钉在人工那一刻，
     * 正推算出来还是那个值并报一条「约束违背」告警，「前置优先」形同虚设。
     */
    private static void degradeToDerived(Task effective) {
        if (effective.constraintType() == ConstraintType.MSO) {
            effective.changeConstraint(ConstraintType.ASAP, null);
        }
        effective.markScheduledTime();
    }

    /** 有入边的任务主键（= 依赖边的后继）。 */
    private static Set<Long> successorsOf(List<Dependency> deps) {
        Set<Long> pks = new LinkedHashSet<>();
        for (Dependency dep : deps) {
            pks.add(dep.successorId());
        }
        return pks;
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
                                         ScheduleResult result, Map<Long, Task> tasks,
                                         List<Long> normalizedTaskPks) {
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
        // 归一行的版本快照也要有：即使没有字段级 item，它仍在受影响集合里
        for (Long pk : normalizedTaskPks) {
            Task task = tasks.get(pk);
            if (task != null) {
                baseVersions.put(pk, task.version());
            }
        }
        return new SchedulePreview(planId, cause, items, result.conflicts(), result.warnings(),
            baseVersions, Instant.now(), normalizedTaskPks);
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

    /**
     * 重算落库后刷新关键路径派生字段（S-03，需求 4.13.2）。
     *
     * <p>取数与算法在 {@link DerivedFieldRefresher}，与撤销路径共用同一口径。
     * 写失败直接抛错，整个 {@code @Transactional} 回滚——包括前面的时间写回与版本推进，
     * 不留半套标记。
     */
    private void refreshDerived(Plan plan, long operatorId) {
        derivedRefresher.refresh(plan, operatorId);
    }

    private PreviewResult toResult(String token, SchedulePreview preview,
                                   ScheduleMetrics metrics) {
        PreviewResult.PreviewSummary summary = new PreviewResult.PreviewSummary(
            preview.changedTaskCount(), preview.conflicts().size(),
            preview.totalDurationDeltaMinutes());
        return new PreviewResult(token, (int) previewTtl.toSeconds(), summary,
            preview.items(), preview.conflicts(), preview.warnings(), metrics);
    }

    // ------------------------------------------------------------------
    // 应用
    // ------------------------------------------------------------------

    /**
     * 版本校验：预览那一刻的版本必须与现在的版本一致。
     *
     * <p>不一致说明预览之后有人动过这些任务。此时若照写，就会拿旧计算结果
     * 覆盖别人的新决定——这不是「合并」，是把人家的工作抹了。
     */
    private void assertVersionsUnchanged(SchedulePreview preview, Map<Long, Task> current) {
        for (Long pk : preview.affectedTaskPks()) {
            Task task = current.get(pk);
            if (task == null) {
                throw new BusinessException(ErrorCode.E30222);
            }
            Integer expected = preview.baseVersions().get(pk);
            if (expected == null || task.version() != expected) {
                throw new BusinessException(ErrorCode.E30220);
            }
        }
    }

    /**
     * 把预览里的字段级变更汇成待写回的行。
     *
     * <p>按主键升序：统一加锁顺序是防死锁的第一道防线（设计 §8.7），
     * 历史上八成的死锁都来自顺序不一致。
     */
    private List<ScheduleUpdate> buildUpdates(SchedulePreview preview, Map<Long, Task> current) {
        Map<Long, Instant> starts = new LinkedHashMap<>();
        Map<Long, Instant> finishes = new LinkedHashMap<>();
        Map<Long, Integer> durations = new LinkedHashMap<>();
        for (PreviewItem item : preview.items()) {
            switch (item.field()) {
                case PLAN_START -> starts.put(item.taskPk(), parseInstant(item.after()));
                case PLAN_FINISH -> finishes.put(item.taskPk(), parseInstant(item.after()));
                case DURATION_MINUTES -> durations.put(item.taskPk(), parseInteger(item.after()));
                default -> {
                    // 枚举里没有第四种字段；真出现时说明数据被改坏了，宁可少写
                }
            }
        }
        List<Long> pks = new ArrayList<>(preview.affectedTaskPks());
        Collections.sort(pks);
        List<ScheduleUpdate> updates = new ArrayList<>();
        for (Long pk : pks) {
            Task task = current.get(pk);
            if (task == null) {
                continue;
            }
            Instant start = resolveTime(starts.get(pk), task, true);
            Instant finish = resolveTime(finishes.get(pk), task, false);
            if (start == null || finish == null) {
                continue;
            }
            updates.add(new ScheduleUpdate(pk, start, finish, durations.get(pk), task.version()));
        }
        return updates;
    }

    /** 取新值；预览没给这一项就用任务当前的值。 */
    private static Instant resolveTime(Instant proposed, Task task, boolean startSide) {
        if (proposed != null) {
            return proposed;
        }
        if (task.planTime() == null) {
            return null;
        }
        return startSide ? task.planTime().start() : task.planTime().finish();
    }

    /**
     * 本次写入后每个任务应当处于的版本号（写前版本 + 1）。
     *
     * <p>调用点固定在批量写回**之前**：这个数是「写库后的版本」的预期值，
     * 写后从对象上读不到原版本（仓储可能复用同一实例），只能预先算好。
     */
    private static Map<Long, Integer> versionsAfterWrite(SchedulePreview preview,
                                                        Map<Long, Task> current) {
        Map<Long, Integer> afterVersions = new LinkedHashMap<>();
        for (Long pk : preview.affectedTaskPks()) {
            Task task = current.get(pk);
            afterVersions.put(pk, task == null ? 0 : task.version() + 1);
        }
        return afterVersions;
    }

    /**
     * 变更集：把预览的字段级变更原样落库，并记上写入后的版本号。
     *
     * <p>{@code afterVersion} 是撤销时的比对依据：撤销前必须确认任务版本仍是
     * 「本次变更后的版本」，否则中间有人改过，不能回退。
     *
     * @param afterVersions 任务 pk → 写库后的版本号；由 {@link #versionsAfterWrite} 在写前算出
     */
    private ChangeSet buildChangeSet(Long planId, SchedulePreview preview,
                                     Map<Long, Integer> afterVersions, long operatorId) {
        List<ChangeItem> items = new ArrayList<>();
        for (PreviewItem item : preview.items()) {
            items.add(new ChangeItem(null, null, item.taskPk(), item.field(),
                item.before(), item.after(), afterVersions.getOrDefault(item.taskPk(), 0)));
        }
        return ChangeSet.record(planId, preview.cause(), null, operatorId, items);
    }

    /**
     * 审计记录：逐条记下改了哪个任务的哪个字段、旧值是什么。
     *
     * <p>不写「把 3 个任务往后挪了 30 分钟」这种概括——它解释不了「凭什么」，
     * 而逐条的旧值新值可以对着任务表一条条核。
     */
    private AuditEntry buildAudit(Long planId, ChangeSet changeSet, SchedulePreview preview,
                                  long operatorId) {
        Map<String, Object> before = new LinkedHashMap<>();
        Map<String, Object> after = new LinkedHashMap<>();
        List<Map<String, Object>> beforeItems = new ArrayList<>();
        List<Map<String, Object>> afterItems = new ArrayList<>();
        for (PreviewItem item : preview.items()) {
            beforeItems.add(auditItem(item, "before"));
            afterItems.add(auditItem(item, "after"));
        }
        before.put("items", beforeItems);
        after.put("changeSetId", changeSet.id());
        after.put("summary", changeSet.summary());
        after.put("items", afterItems);
        return new AuditEntry(planId, AuditAction.RESCHEDULE, "CHANGE_SET",
            String.valueOf(changeSet.id()), before, after, operatorId, AuditEntry.RESULT_SUCCESS);
    }

    private static Map<String, Object> auditItem(PreviewItem item, String which) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("taskPk", item.taskPk());
        row.put("taskId", item.taskId());
        row.put("field", item.field().column());
        row.put(which, "before".equals(which) ? item.before() : item.after());
        return row;
    }

    private static Instant parseInstant(String raw) {
        return raw == null || raw.isBlank() ? null : Instant.parse(raw);
    }

    private static Integer parseInteger(String raw) {
        return raw == null || raw.isBlank() ? null : Integer.valueOf(raw.trim());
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

    /**
     * 种子处理结果：{@code diffs} 是逐条种子的前后值，{@code degraded} 是被静默归一、
     * 要按前置推导重算的种子主键（进闭包但不再当「用户前提」）。
     */
    private record SeedEdit(List<SeedDiff> diffs, List<Long> degraded) {
    }
}
