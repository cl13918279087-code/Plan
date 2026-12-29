package com.bank.cutplan.application.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.model.ChangeField;
import com.bank.cutplan.schedule.domain.model.ChangeItem;
import com.bank.cutplan.schedule.domain.model.ChangeSet;
import com.bank.cutplan.schedule.domain.model.PreviewItem;
import com.bank.cutplan.schedule.domain.model.ScheduleMetrics;
import com.bank.cutplan.schedule.domain.model.SchedulePreview;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.ConflictType;
import com.bank.cutplan.schedule.domain.repository.InMemoryChangeSetRepository;
import com.bank.cutplan.schedule.domain.repository.InMemoryPreviewStore;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ClockSupport;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditAction;
import com.bank.cutplan.shared.audit.InMemoryAuditLogRepository;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.TimeSource;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryDependencyRepository;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import com.bank.cutplan.task.domain.repository.ScheduleUpdate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-S2-09：重算预览。
 *
 * <p>要守住三件事：预览**不落库**、令牌**5 分钟过期**、令牌**取即删**。
 * 前两条是需求 F-4.4.3 的硬要求，第三条是防重放——同一个令牌提交两次
 * 就等于把同一批变更写了两遍。
 */
class RescheduleServiceTest {

    private static final Long PLAN_ID = 1L;
    private static final Long CALENDAR_ID = 77L;
    private static final Instant PROJECT_START = Instant.parse("2026-12-20T09:00:00Z");
    private static final Duration PREVIEW_TTL = Duration.ofMinutes(5);

    private InMemoryTaskRepository taskRepo;
    private InMemoryDependencyRepository depRepo;
    private InMemoryPreviewStore<SchedulePreview> previewStore;
    private InMemoryChangeSetRepository changeSetRepo;
    private InMemoryAuditLogRepository auditLog;
    private RescheduleService service;
    private Plan plan;
    private Clock originalClock;

    @BeforeEach
    void setUp() {
        originalClock = ClockSupport.clock();
        taskRepo = new InMemoryTaskRepository();
        depRepo = new InMemoryDependencyRepository();
        previewStore = new InMemoryPreviewStore<>();
        changeSetRepo = new InMemoryChangeSetRepository();
        auditLog = new InMemoryAuditLogRepository();
        plan = buildPlan();
        service = new RescheduleService(new ReschedulePorts(taskRepo, depRepo, planRepo(plan),
            calendarRepo(buildCalendar()), changeSetRepo, auditLog, previewStore),
            new TopoOrderCache(), new ScheduleMetricsRecorder(), PREVIEW_TTL);
    }

    @AfterEach
    void tearDown() {
        ClockSupport.install(originalClock);
    }

    // ------------------------------------------------------------------
    // 用例
    // ------------------------------------------------------------------

    @Test
    @DisplayName("预览不落库：任务时间与版本都没被改写")
    void previewDoesNotPersist() {
        seedChain();

        PreviewResult result = service.preview(PLAN_ID,
            List.of(SeedChange.withTime(1L, Instant.parse("2026-12-20T10:30:00Z"),
                Instant.parse("2026-12-20T11:30:00Z"))),
            ChangeCause.MANUAL, 9L);

        assertThat(result.items()).isNotEmpty();
        Task a = taskRepo.findById(1L).orElseThrow();
        Task b = taskRepo.findById(2L).orElseThrow();
        assertThat(a.planTime().start()).isEqualTo(Instant.parse("2026-12-20T09:00:00Z"));
        assertThat(a.version()).isZero();
        assertThat(b.planTime().start()).isEqualTo(Instant.parse("2026-12-20T10:00:00Z"));
        assertThat(b.version()).isZero();
    }

    @Test
    @DisplayName("预览内容：种子自身的改动 + 下游级联，各记开始/完成两项")
    void previewCoversSeedAndDownstream() {
        seedChain();

        PreviewResult result = service.preview(PLAN_ID,
            List.of(SeedChange.withTime(1L, Instant.parse("2026-12-20T10:30:00Z"),
                Instant.parse("2026-12-20T11:30:00Z"))),
            ChangeCause.MANUAL, 9L);

        assertThat(result.summary().changed()).isEqualTo(2);
        assertThat(result.items()).extracting(PreviewItem::field)
            .containsExactly(ChangeField.PLAN_START, ChangeField.PLAN_FINISH,
                ChangeField.PLAN_START, ChangeField.PLAN_FINISH);
        assertThat(result.items()).extracting(PreviewItem::taskPk)
            .containsExactly(1L, 1L, 2L, 2L);
        // 下游 B 顺延到 11:30 开始
        assertThat(result.items().get(2).after()).isEqualTo("2026-12-20T11:30:00Z");
    }

    @Test
    @DisplayName("种子改动已落库的形态：只给主键，只产出下游级联")
    void previewWithPersistedSeedOnlyCascade() {
        seedChain();

        PreviewResult result = service.preview(PLAN_ID, List.of(SeedChange.ofTask(1L)),
            ChangeCause.MANUAL, 9L);

        // A 已经是 09:00–10:00，B 在其后，无需变动
        assertThat(result.items()).isEmpty();
        assertThat(result.summary().changed()).isZero();
    }

    @Test
    @DisplayName("令牌 5 分钟过期：过期后取不到，预览作废")
    void tokenExpiresAfterFiveMinutes() {
        ClockSupport.install(Clock.fixed(PROJECT_START, ZoneOffset.UTC));
        seedChain();

        PreviewResult result = service.preview(PLAN_ID,
            List.of(SeedChange.withTime(1L, Instant.parse("2026-12-20T10:30:00Z"),
                Instant.parse("2026-12-20T11:30:00Z"))),
            ChangeCause.MANUAL, 9L);

        ClockSupport.install(Clock.fixed(PROJECT_START.plusSeconds(299), ZoneOffset.UTC));
        assertThat(previewStore.peek("preview:1", result.previewToken())).isPresent();

        ClockSupport.install(Clock.fixed(PROJECT_START.plusSeconds(300), ZoneOffset.UTC));
        assertThat(previewStore.peek("preview:1", result.previewToken())).isEmpty();
    }

    @Test
    @DisplayName("令牌取即删：同一个令牌不能提交两次")
    void tokenIsTakenOnce() {
        seedChain();

        PreviewResult result = service.preview(PLAN_ID,
            List.of(SeedChange.withTime(1L, Instant.parse("2026-12-20T10:30:00Z"),
                Instant.parse("2026-12-20T11:30:00Z"))),
            ChangeCause.MANUAL, 9L);

        assertThat(previewStore.take("preview:1", result.previewToken())).isPresent();
        assertThat(previewStore.take("preview:1", result.previewToken())).isEmpty();
    }

    @Test
    @DisplayName("版本快照：受影响任务的版本被记进预览，应用阶段据此判定漂移")
    void previewCarriesBaseVersions() {
        seedChain();

        PreviewResult result = service.preview(PLAN_ID,
            List.of(SeedChange.withTime(1L, Instant.parse("2026-12-20T10:30:00Z"),
                Instant.parse("2026-12-20T11:30:00Z"))),
            ChangeCause.MANUAL, 9L);

        SchedulePreview stored = previewStore.take("preview:1", result.previewToken()).orElseThrow();
        assertThat(stored.baseVersions()).containsOnlyKeys(1L, 2L);
        assertThat(stored.baseVersions().get(1L)).isZero();
        assertThat(stored.affectedTaskPks()).containsExactly(1L, 2L);
    }

    @Test
    @DisplayName("锁定节点被上游挤掉：预览带出冲突，但不自动改锁定时间")
    void lockedConflictIsReported() {
        seedChain();
        Task b = taskRepo.findById(2L).orElseThrow();
        b.lockTime(true);

        PreviewResult result = service.preview(PLAN_ID,
            List.of(SeedChange.withTime(1L, Instant.parse("2026-12-20T11:00:00Z"),
                Instant.parse("2026-12-20T12:00:00Z"))),
            ChangeCause.MANUAL, 9L);

        assertThat(result.conflicts()).hasSize(1);
        assertThat(result.conflicts().get(0).taskPk()).isEqualTo(2L);
        assertThat(result.conflicts().get(0).type()).isEqualTo(ConflictType.CONSTRAINT_BROKEN);
        assertThat(result.summary().conflicts()).isEqualTo(1);
    }

    @Test
    @DisplayName("改了工期：预览带出工期项，工期净变化可读")
    void previewReportsDurationChange() {
        seedChain();

        PreviewResult result = service.preview(PLAN_ID,
            List.of(SeedChange.withDuration(1L, 180)), ChangeCause.MANUAL, 9L);

        assertThat(result.items()).extracting(PreviewItem::field)
            .contains(ChangeField.DURATION_MINUTES);
        // 原工期 60 分钟（09:00–10:00），改为 180 分钟，净增 120
        assertThat(result.summary().totalDurationDeltaMinutes()).isEqualTo(120);
    }

    @Test
    @DisplayName("种子不存在：直接拒绝，不给一个空预览")
    void unknownSeedIsRejected() {
        seedChain();

        assertThatThrownBy(() -> service.preview(PLAN_ID, List.of(SeedChange.ofTask(99L)),
            ChangeCause.MANUAL, 9L))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("空种子：拒绝，重算必须有变更起点")
    void emptySeedIsRejected() {
        seedChain();

        assertThatThrownBy(() -> service.preview(PLAN_ID, List.of(), ChangeCause.MANUAL, 9L))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("四段耗时齐全：每次重算都带 closure/topo/forward/serialize")
    void everyRecomputeReportsFourSegments() {
        seedChain();

        PreviewResult result = service.preview(PLAN_ID,
            List.of(SeedChange.withTime(1L, Instant.parse("2026-12-20T10:30:00Z"),
                Instant.parse("2026-12-20T11:30:00Z"))),
            ChangeCause.MANUAL, 9L);

        ScheduleMetrics metrics = result.metrics();
        assertThat(metrics).isNotNull();
        assertThat(metrics.closureMs()).isNotNegative();
        assertThat(metrics.topoMs()).isNotNegative();
        assertThat(metrics.forwardMs()).isNotNegative();
        assertThat(metrics.serializeMs()).isNotNegative();
        assertThat(metrics.totalMs()).isNotNegative();
        // 日志行必须是 key=value，采集侧要按字段切分出直方图
        assertThat(metrics.describe())
            .contains("closureMs=").contains("topoMs=")
            .contains("forwardMs=").contains("serializeMs=").contains("totalMs=");
    }

    // ------------------------------------------------------------------
    // 应用（A-11）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("应用成功：种子与下游的时间被改写，并生成变更集与审计")
    void applyWritesChanges() {
        seedChain();
        String token = previewShift();

        ApplyResult result = service.apply(PLAN_ID, token, true, 9L);

        assertThat(result.changedTaskCount()).isEqualTo(2);
        assertThat(result.changedItemCount()).isEqualTo(4);
        assertThat(result.changeSetId()).isNotNull();
        Task a = taskRepo.findById(1L).orElseThrow();
        Task b = taskRepo.findById(2L).orElseThrow();
        assertThat(a.planTime().start()).isEqualTo(Instant.parse("2026-12-20T10:30:00Z"));
        assertThat(b.planTime().start()).isEqualTo(Instant.parse("2026-12-20T11:30:00Z"));
        assertThat(changeSetRepo.findById(result.changeSetId())).isPresent();
        assertThat(auditLog.countOf(AuditAction.RESCHEDULE)).isEqualTo(1);
    }

    @Test
    @DisplayName("版本漂移：预览后有人改过同一批任务，整体失败且一个字节都不写")
    void versionDriftIsRejected() {
        seedChain();
        String token = previewShift();
        // 模拟「别人在预览之后改了 B」
        Task b = taskRepo.findById(2L).orElseThrow();
        b.restoreIdentity(b.id(), b.version() + 1);

        assertThatThrownBy(() -> service.apply(PLAN_ID, token, true, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30220);

        Task a = taskRepo.findById(1L).orElseThrow();
        assertThat(a.planTime().start()).isEqualTo(Instant.parse("2026-12-20T09:00:00Z"));
        assertThat(changeSetRepo.findRecent(PLAN_ID, 10)).isEmpty();
        assertThat(auditLog.entries()).isEmpty();
    }

    @Test
    @DisplayName("冲突未确认：拒绝应用，前端需先让用户确认")
    void conflictBlocksApply() {
        seedChain();
        taskRepo.findById(2L).orElseThrow().lockTime(true);
        String token = previewShift();

        assertThatThrownBy(() -> service.apply(PLAN_ID, token, false, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30413);
    }

    @Test
    @DisplayName("令牌只能用一次：第二次提交报预览过期")
    void tokenCannotBeReplayed() {
        seedChain();
        String token = previewShift();
        service.apply(PLAN_ID, token, true, 9L);

        assertThatThrownBy(() -> service.apply(PLAN_ID, token, true, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30410);
    }

    @Test
    @DisplayName("不存在的令牌：直接报预览过期")
    void unknownTokenIsRejected() {
        seedChain();

        assertThatThrownBy(() -> service.apply(PLAN_ID, "pv_none", true, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30410);
    }

    // ------------------------------------------------------------------
    // 门禁与取数兜底（切片 38）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("应用时操作人为空或非法：拒绝 —— 变更集要记是谁改的，没有操作人就没法追责")
    void applyRequiresOperator() {
        seedChain();
        String token = previewShift();

        assertThatThrownBy(() -> service.apply(PLAN_ID, token, true, null))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10001);
        assertThatThrownBy(() -> service.apply(PLAN_ID, token, true, 0L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10001);
    }

    @Test
    @DisplayName("计划不存在：报 E20002，不是 NPE（前端拿到的应该是可读错误）")
    void unknownPlan() {
        RescheduleService orphan = new RescheduleService(
            new ReschedulePorts(taskRepo, depRepo, id -> Optional.empty(),
                calendarRepo(buildCalendar()), changeSetRepo, auditLog, previewStore),
            new TopoOrderCache(), new ScheduleMetricsRecorder(), PREVIEW_TTL);

        assertThatThrownBy(() -> orphan.preview(999L,
            List.of(SeedChange.withTime(1L, PROJECT_START, PROJECT_START.plusSeconds(3600))),
            ChangeCause.MANUAL, 9L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E20002);
    }

    @Test
    @DisplayName("计划日历不在 findByPlan 结果里：回退按 id 单查（否则重算会当成没有日历）")
    void calendarResolvedByIdWhenMissingFromPlanList() {
        // 领域不允许计划没有日历（changeCalendar 拒 null），所以「无日历」只能走
        // 「未随计划列表加载」这条真实路径：日历单独按 id 查得到
        RescheduleService byIdOnly = new RescheduleService(
            new ReschedulePorts(taskRepo, depRepo, planRepo(plan),
                new PlanCalendarRepository() {
                    @Override
                    public Optional<PlanCalendar> findById(Long calendarId) {
                        return CALENDAR_ID.equals(calendarId)
                            ? Optional.of(buildCalendar()) : Optional.empty();
                    }

                    @Override
                    public List<PlanCalendar> findByPlan(Long planId) {
                        // 预加载没带出来（缓存未命中、刚建的日历都会这样）
                        return List.of();
                    }
                }, changeSetRepo, auditLog, previewStore),
            new TopoOrderCache(), new ScheduleMetricsRecorder(), PREVIEW_TTL);
        seedChain();

        PreviewResult result = byIdOnly.preview(PLAN_ID,
            List.of(SeedChange.withTime(1L, Instant.parse("2026-12-20T10:30:00Z"),
                Instant.parse("2026-12-20T11:30:00Z"))),
            ChangeCause.MANUAL, 9L);

        assertThat(result.items()).isNotEmpty();
    }

    @Test
    @DisplayName("计划日历既不在列表里也查不到：退回 7×24，重算要能出结果而不是抛「日历不存在」")
    void calendarMissingEverywhereFallsBackToContinuous() {
        // 日历被删、或成员权限变更导致查不到——这时排程不该整个挂掉：
        // 7×24 连续时间至少让它算出一个自洽结果，用户再补配日历即可
        RescheduleService noCalendar = new RescheduleService(
            new ReschedulePorts(taskRepo, depRepo, planRepo(plan),
                new PlanCalendarRepository() {
                    @Override
                    public Optional<PlanCalendar> findById(Long calendarId) {
                        return Optional.empty();
                    }

                    @Override
                    public List<PlanCalendar> findByPlan(Long planId) {
                        return List.of();
                    }
                }, changeSetRepo, auditLog, previewStore),
            new TopoOrderCache(), new ScheduleMetricsRecorder(), PREVIEW_TTL);
        seedChain();

        PreviewResult result = noCalendar.preview(PLAN_ID,
            List.of(SeedChange.withTime(1L, Instant.parse("2026-12-20T10:30:00Z"),
                Instant.parse("2026-12-20T11:30:00Z"))),
            ChangeCause.MANUAL, 9L);

        // 连续时间下 A 挪到 10:30–11:30，B 顺延到 11:30–12:30
        assertThat(result.items()).extracting(PreviewItem::field)
            .contains(ChangeField.PLAN_START, ChangeField.PLAN_FINISH);
        assertThat(result.items()).anySatisfy(item ->
            assertThat(item.after()).isIn("2026-12-20T11:30:00Z", "2026-12-20T12:30:00Z"));
    }

    @Test
    @DisplayName("任务没有工期也没有时间：改工期只改工期，不去编造一个开始时间")
    void taskWithoutTimeOrDuration() {
        Task bare = Task.create(PLAN_ID, TaskId.ofSequence(9), "空任务", null,
            WbsCode.root(9), 9);
        bare.restoreIdentity(9L, 0);
        taskRepo.save(bare);

        PreviewResult result = service.preview(PLAN_ID, List.of(SeedChange.withDuration(9L, 90)),
            ChangeCause.MANUAL, 9L);

        // 口径确认：工期已填、时间未定的任务会被正推排到最早可开工时刻，
        // 因此除工期项外还会带出开始/完成两项——这正是「只给工期也能排」的体现
        assertThat(result.items()).extracting(PreviewItem::field)
            .contains(ChangeField.DURATION_MINUTES, ChangeField.PLAN_START,
                ChangeField.PLAN_FINISH);
        // 变更前工期为空时任务侧是 Duration.zero()，预览里落成 "0"（不是 null）：
        // 净变化按「从 0 到 90」算，不能 NPE，也不能因为 null 把 90 吞掉
        assertThat(result.items()).filteredOn(i -> i.field() == ChangeField.DURATION_MINUTES)
            .singleElement()
            .satisfies(i -> {
                assertThat(i.before()).isEqualTo("0");
                assertThat(i.after()).isEqualTo("90");
            });
        assertThat(result.summary().totalDurationDeltaMinutes()).isEqualTo(90);
    }

    // ------------------------------------------------------------------
    // 字段装配与版本号（切片 40）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("应用工期变更：工期真的写回库里，变更集记的 afterVersion 与写后的版本一致")
    void applyWritesDurationChange() {
        seedChain();
        PreviewResult preview = service.preview(PLAN_ID,
            List.of(SeedChange.withDuration(1L, 180)), ChangeCause.MANUAL, 9L);

        ApplyResult result = service.apply(PLAN_ID, preview.previewToken(), true, 9L);

        // 装配漏了 durations.get(pk) 时，预览说「工期改到 180」而库里仍是 60——
        // 这种偏差不报错，只在下次重算里表现为「怎么又变回去了」
        Task a = taskRepo.findById(1L).orElseThrow();
        assertThat(a.duration().minutes()).isEqualTo(180);
        assertThat(a.planTime().start()).isEqualTo(Instant.parse("2026-12-20T09:00:00Z"));
        assertThat(a.planTime().finish()).isEqualTo(Instant.parse("2026-12-20T12:00:00Z"));
        assertThat(a.version()).isEqualTo(1);

        ChangeSet set = changeSetRepo.findById(result.changeSetId()).orElseThrow();
        ChangeItem duration = set.items().stream()
            .filter(i -> i.field() == ChangeField.DURATION_MINUTES)
            .findFirst().orElseThrow();
        assertThat(duration.beforeValue()).isEqualTo("60");
        assertThat(duration.afterValue()).isEqualTo("180");
        assertThat(duration.afterVersion()).isEqualTo(a.version());
        // 撤销按 afterVersion 比对：每一行都必须记「写库后的版本」，差一个就撤不动
        assertThat(set.items()).allSatisfy(i -> assertThat(i.afterVersion()).isEqualTo(1));
        // 级联任务 B 被挤到 12:00：工期不动，只是时间平移
        Task b = taskRepo.findById(2L).orElseThrow();
        assertThat(b.planTime().start()).isEqualTo(Instant.parse("2026-12-20T12:00:00Z"));
        assertThat(b.duration().minutes()).isEqualTo(60);
    }

    @Test
    @DisplayName("批量写回按主键升序下发：统一加锁顺序是防死锁的前提")
    void updatesAreWrittenInPrimaryKeyOrder() {
        seedChain();
        // 两个互不依赖的任务，种子故意按主键倒序给：装配若不排序，写回顺序随预览顺序走
        taskRepo.save(task(5L, "任务E", "2026-12-21T09:00:00Z", "2026-12-21T10:00:00Z"));
        taskRepo.save(task(3L, "任务C", "2026-12-21T09:00:00Z", "2026-12-21T10:00:00Z"));
        CapturingTaskRepository capturing = new CapturingTaskRepository();
        taskRepo.findByPlan(PLAN_ID).forEach(capturing::save);
        taskRepo.findByIds(List.of(1L, 2L, 3L, 5L)).forEach(t -> capturing.save(t));
        RescheduleService ordered = serviceWith(capturing);

        PreviewResult preview = ordered.preview(PLAN_ID, List.of(
            SeedChange.withTime(5L, Instant.parse("2026-12-21T11:00:00Z"),
                Instant.parse("2026-12-21T12:00:00Z")),
            SeedChange.withTime(3L, Instant.parse("2026-12-21T11:00:00Z"),
                Instant.parse("2026-12-21T12:00:00Z"))), ChangeCause.MANUAL, 9L);
        ordered.apply(PLAN_ID, preview.previewToken(), true, 9L);

        assertThat(capturing.captured()).extracting(ScheduleUpdate::taskPk)
            .containsExactly(3L, 5L);
    }

    @Test
    @DisplayName("批量写回只写了一部分：整批判失败，不落变更集（否则记的和写的不一致）")
    void partialBatchWriteIsRejected() {
        seedChain();
        HalfWritingTaskRepository half = new HalfWritingTaskRepository();
        taskRepo.findByPlan(PLAN_ID).forEach(half::save);
        RescheduleService fragile = serviceWith(half);
        String token = previewShift(fragile);

        assertThatThrownBy(() -> fragile.apply(PLAN_ID, token, true, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30220);
        assertThat(changeSetRepo.findRecent(PLAN_ID, 10)).isEmpty();
        assertThat(auditLog.entries()).isEmpty();
    }

    @Test
    @DisplayName("预览之后任务被删：报 E30222，不是 NPE，也不写半截")
    void vanishedTaskAfterPreviewIsRejected() {
        seedChain();
        String token = previewShift();
        // 预览之后别人删了 B：取数取不到，装配前就该拦下
        taskRepo.findById(2L).orElseThrow().markDeleted();

        assertThatThrownBy(() -> service.apply(PLAN_ID, token, true, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30222);
        assertThat(changeSetRepo.findRecent(PLAN_ID, 10)).isEmpty();
    }

    @Test
    @DisplayName("决策②-1：有前置的人工任务被当种子拖走 → 静默归一、不报错，时间按前置推导")
    void manualSeedTimeOnDependentTaskIsDegradedToDerived() {
        seedChain();
        taskRepo.findById(2L).orElseThrow().markManualTime(7L);
        // 一次拖两件：A 推到 10:30（真改），B 人工拖到 09:30（应被归一，A 才是前提）
        PreviewResult result = service.preview(PLAN_ID, List.of(
            SeedChange.withTime(1L, Instant.parse("2026-12-20T10:30:00Z"),
                Instant.parse("2026-12-20T11:30:00Z")),
            SeedChange.withTime(2L, Instant.parse("2026-12-20T09:30:00Z"),
                Instant.parse("2026-12-20T10:30:00Z"))),
            ChangeCause.MANUAL, 9L);

        // 种子时间被丢掉（一条 09:30 的项也不应出现），B 按前置 A 推到 11:30
        assertThat(result.items().stream().noneMatch(item -> item.after().contains("09:30")))
            .isTrue();
        assertThat(result.items()).anySatisfy(item -> {
            assertThat(item.taskPk()).isEqualTo(2L);
            assertThat(item.field()).isEqualTo(ChangeField.PLAN_START);
            assertThat(item.after()).contains("11:30");
        });
        assertThat(result.conflicts()).isEmpty();
        assertThat(result.summary().conflicts()).isZero();
    }

    @Test
    @DisplayName("归一后应用：写回的是前置推导的时间，来源列退回 SCHEDULED")
    void applyWritesDerivedTimeForDegradedManualSeed() {
        seedChain();
        taskRepo.findById(2L).orElseThrow().markManualTime(7L);
        PreviewResult preview = service.preview(PLAN_ID, List.of(
            SeedChange.withTime(1L, Instant.parse("2026-12-20T10:30:00Z"),
                Instant.parse("2026-12-20T11:30:00Z")),
            SeedChange.withTime(2L, Instant.parse("2026-12-20T11:30:00Z"),
                Instant.parse("2026-12-20T12:30:00Z"))),
            ChangeCause.MANUAL, 9L);
        assertThat(preview.conflicts()).isEmpty();

        service.apply(PLAN_ID, preview.previewToken(), true, 9L);

        Task b = taskRepo.findById(2L).orElseThrow();
        // A 10:30–11:30，B 只能从 11:30 起（种子给的 11:30 已被归一，按前置推）
        assertThat(b.planTime().start()).isEqualTo(Instant.parse("2026-12-20T11:30:00Z"));
        assertThat(b.planTime().finish()).isEqualTo(Instant.parse("2026-12-20T12:30:00Z"));
        // S-13e2b2：来源与留痕落库（否则库里仍是 MANUAL，界面显示「人工指定」但时间是推出来的）
        assertThat(b.timeSource()).isEqualTo(TimeSource.SCHEDULED);
        assertThat(b.timeSourceBy()).isNull();
        assertThat(b.timeSourceAt()).isNull();
    }

    @Test
    @DisplayName("归一落库只碰被归一的种子：无前置人工种子与同批下游仍保各自来源")
    void normalizeTimeSourceTouchesOnlyDegradedSeed() {
        seedChain();
        // A 无前置：人工指定合法；B 有前置：被归一
        taskRepo.findById(1L).orElseThrow().markManualTime(7L);
        taskRepo.findById(2L).orElseThrow().markManualTime(8L);
        PreviewResult preview = service.preview(PLAN_ID, List.of(
            SeedChange.withTime(1L, Instant.parse("2026-12-20T10:30:00Z"),
                Instant.parse("2026-12-20T11:30:00Z")),
            SeedChange.withTime(2L, Instant.parse("2026-12-20T09:30:00Z"),
                Instant.parse("2026-12-20T10:30:00Z"))),
            ChangeCause.MANUAL, 9L);

        service.apply(PLAN_ID, preview.previewToken(), true, 9L);

        Task a = taskRepo.findById(1L).orElseThrow();
        Task b = taskRepo.findById(2L).orElseThrow();
        // A 是合法人工种子：来源必须还是 MANUAL 且保留操作人 7
        assertThat(a.timeSource()).isEqualTo(TimeSource.MANUAL);
        assertThat(a.timeSourceBy()).isEqualTo(7L);
        // B 被归一：退回 SCHEDULED，留痕清空
        assertThat(b.timeSource()).isEqualTo(TimeSource.SCHEDULED);
        assertThat(b.timeSourceBy()).isNull();
    }

    @Test
    @DisplayName("归一落库同步把 MSO 约束清成 ASAP（不落库则下次重算又被钉回人工时刻）")
    void normalizeTimeSourceClearsMsoConstraint() {
        seedChain();
        Task b = taskRepo.findById(2L).orElseThrow();
        b.markManualTime(7L);
        b.changeConstraint(ConstraintType.MSO, Instant.parse("2026-12-20T09:30:00Z"));
        taskRepo.save(b);
        PreviewResult preview = service.preview(PLAN_ID, List.of(
            SeedChange.withTime(2L, Instant.parse("2026-12-20T09:30:00Z"),
                Instant.parse("2026-12-20T10:30:00Z"))),
            ChangeCause.MANUAL, 9L);

        service.apply(PLAN_ID, preview.previewToken(), true, 9L);

        Task after = taskRepo.findById(2L).orElseThrow();
        assertThat(after.constraintType()).isEqualTo(ConstraintType.ASAP);
        assertThat(after.constraintDate()).isNull();
        assertThat(after.timeSource()).isEqualTo(TimeSource.SCHEDULED);
    }

    @Test
    @DisplayName("脏数据带 MSO 约束：归一后按前置推导，不出约束违背告警")
    void degradedManualSeedWithMsoConstraintIsTreatedAsAsap() {
        seedChain();
        Task b = taskRepo.findById(2L).orElseThrow();
        b.markManualTime(7L);
        b.changeConstraint(ConstraintType.MSO, Instant.parse("2026-12-20T09:30:00Z"));
        taskRepo.save(b);

        PreviewResult result = service.preview(PLAN_ID, List.of(
            SeedChange.withTime(1L, Instant.parse("2026-12-20T10:30:00Z"),
                Instant.parse("2026-12-20T11:30:00Z")),
            SeedChange.withTime(2L, Instant.parse("2026-12-20T09:30:00Z"),
                Instant.parse("2026-12-20T10:30:00Z"))),
            ChangeCause.MANUAL, 9L);

        // MSO 已清成 ASAP：不再有「约束钉在 09:30」引发的违背告警
        assertThat(result.warnings()).isEmpty();
        assertThat(result.items()).anySatisfy(item -> {
            assertThat(item.taskPk()).isEqualTo(2L);
            assertThat(item.field()).isEqualTo(ChangeField.PLAN_START);
            assertThat(item.after()).contains("11:30");
        });
    }

    /** 预览一次「A 改到 10:30」并返回令牌。 */
    private String previewShift() {
        return previewShift(service);
    }

    private String previewShift(RescheduleService target) {
        PreviewResult result = target.preview(PLAN_ID,
            List.of(SeedChange.withTime(1L, Instant.parse("2026-12-20T10:30:00Z"),
                Instant.parse("2026-12-20T11:30:00Z"))),
            ChangeCause.MANUAL, 9L);
        return result.previewToken();
    }

    /** 换一个任务仓储重建服务（只在需要观察/干预写回时用）。 */
    private RescheduleService serviceWith(com.bank.cutplan.task.domain.repository.TaskRepository repo) {
        return new RescheduleService(new ReschedulePorts(repo, depRepo, planRepo(plan),
            calendarRepo(buildCalendar()), changeSetRepo, auditLog, previewStore),
            new TopoOrderCache(), new ScheduleMetricsRecorder(), PREVIEW_TTL);
    }

    /** 记录下发的写回批次（用于断言顺序）。 */
    private static final class CapturingTaskRepository extends InMemoryTaskRepository {
        private final List<ScheduleUpdate> captured = new java.util.ArrayList<>();

        @Override
        public int updateScheduleBatch(List<ScheduleUpdate> updates, long operatorId) {
            captured.addAll(updates);
            return super.updateScheduleBatch(updates, operatorId);
        }

        List<ScheduleUpdate> captured() {
            return captured;
        }
    }

    /** 只写回第一行：模拟批里有一行版本对不上、库只写了一部分的情形。 */
    private static final class HalfWritingTaskRepository extends InMemoryTaskRepository {
        @Override
        public int updateScheduleBatch(List<ScheduleUpdate> updates, long operatorId) {
            return super.updateScheduleBatch(updates.subList(0, 1), operatorId);
        }
    }

    // ------------------------------------------------------------------
    // 夹具
    // ------------------------------------------------------------------

    /** A 09:00–10:00 → B 10:00–11:00，FS 依赖。 */
    @Test
    @DisplayName("S-03：重算后派生字段与关键路径一致，旧的关键标记被整行覆盖抹掉")
    void applyRefreshesCriticalPathFlags() {
        // A→B、A→C、C→D；B 比 D 早完工 1 小时 ⇒ B 非关键 TF=60，其余 TF=0
        taskRepo.save(task(1L, "任务A", "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z"));
        taskRepo.save(task(2L, "任务B", "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z"));
        taskRepo.save(task(3L, "任务C", "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z"));
        taskRepo.save(task(4L, "任务D", "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z"));
        depRepo.seed(1L, PLAN_ID, 1L, 2L, 0);
        depRepo.seed(2L, PLAN_ID, 1L, 3L, 0);
        depRepo.seed(3L, PLAN_ID, 3L, 4L, 0);
        // B 上一轮被标成关键：整行覆盖必须把它抹掉，不能残留假红
        taskRepo.updateDerivedBatch(List.of(
            new com.bank.cutplan.task.domain.repository.TaskRepository.DerivedUpdate(2L, true, 0)), 9L);

        String token = previewShift();
        service.apply(PLAN_ID, token, true, 9L);

        assertThat(taskRepo.derivedFlags().get(1L).critical()).isTrue();
        assertThat(taskRepo.derivedFlags().get(1L).totalFloatMinutes()).isZero();
        assertThat(taskRepo.derivedFlags().get(2L).critical()).isFalse();
        assertThat(taskRepo.derivedFlags().get(2L).totalFloatMinutes()).isEqualTo(60);
        assertThat(taskRepo.derivedFlags().get(3L).critical()).isTrue();
        assertThat(taskRepo.derivedFlags().get(4L).critical()).isTrue();
    }

    @Test
    @DisplayName("S-03：未排期任务也得一行（critical=false、float=null），不沿旧值")
    void applyResetsFlagOfUnscheduledTask() {
        seedChain();
        Task idle = Task.create(PLAN_ID, TaskId.ofSequence(9L), "未排期任务", null,
            WbsCode.root(9), 9);
        idle.restoreIdentity(9L, 0);
        taskRepo.save(idle);
        taskRepo.updateDerivedBatch(List.of(
            new com.bank.cutplan.task.domain.repository.TaskRepository.DerivedUpdate(9L, true, 0)), 9L);

        String token = previewShift();
        service.apply(PLAN_ID, token, true, 9L);

        assertThat(taskRepo.derivedFlags().get(9L).critical()).isFalse();
        assertThat(taskRepo.derivedFlags().get(9L).totalFloatMinutes()).isNull();
    }

    @Test
    @DisplayName("S-03：派生字段只写成功一部分 → 报 E30220，不落变更集与审计")
    void partialDerivedWriteIsRejected() {
        seedChain();
        HalfDerivedTaskRepository half = new HalfDerivedTaskRepository();
        taskRepo.findByPlan(PLAN_ID).forEach(half::save);
        RescheduleService fragile = serviceWith(half);
        String token = previewShift(fragile);

        assertThatThrownBy(() -> fragile.apply(PLAN_ID, token, true, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30220);
        assertThat(changeSetRepo.findRecent(PLAN_ID, 10)).isEmpty();
        assertThat(auditLog.entries()).isEmpty();
    }

    /** 派生字段少写一行：模拟并发软删/改写导致行数对不上。 */
    private static final class HalfDerivedTaskRepository extends InMemoryTaskRepository {
        @Override
        public int updateDerivedBatch(List<DerivedUpdate> updates, long operatorId) {
            return super.updateDerivedBatch(updates.subList(0, updates.size() - 1), operatorId);
        }
    }

    @Test
    @DisplayName("设截止日期不改变重算结果：两任务都超期时预览项与未设截止时逐项一致")
    void deadlineDoesNotChangeReschedule() {
        seedChain();
        List<SeedChange> seeds = List.of(SeedChange.withTime(1L,
            Instant.parse("2026-12-20T10:30:00Z"), Instant.parse("2026-12-20T11:30:00Z")));
        PreviewResult before = service.preview(PLAN_ID, seeds, ChangeCause.MANUAL, 9L);

        // 截止日期比两个任务的计划完成都早得多（早已超期），若它被当成约束参与排程，
        // 下游 B 的级联时间或项数就会变——这里逐项钉住「只预警、不排程」
        Task a = taskRepo.findById(1L).orElseThrow();
        Task b = taskRepo.findById(2L).orElseThrow();
        a.changeDeadline(Instant.parse("2026-12-20T09:10:00Z"));
        b.changeDeadline(Instant.parse("2026-12-20T09:20:00Z"));
        taskRepo.save(a);
        taskRepo.save(b);
        PreviewResult after = service.preview(PLAN_ID, seeds, ChangeCause.MANUAL, 9L);

        assertThat(after.items()).hasSameSizeAs(before.items());
        assertThat(after.items()).extracting(PreviewItem::taskPk, PreviewItem::field,
                PreviewItem::before, PreviewItem::after)
            .containsExactlyElementsOf(before.items().stream()
                .map(i -> org.assertj.core.groups.Tuple.tuple(i.taskPk(), i.field(),
                    i.before(), i.after())).toList());
        assertThat(taskRepo.findById(1L).orElseThrow().deadline())
            .isEqualTo(Instant.parse("2026-12-20T09:10:00Z"));
    }

    @Test
    @DisplayName("S-43c：未排期任务只改工期 → 正推会把它当种子排到项目起点，工期一并落库")
    void durationOnlySeedOnUnscheduledTaskGetsScheduledAndPersisted() {
        seedChain();
        taskRepo.save(unscheduledTask(9L));

        PreviewResult preview = service.preview(PLAN_ID,
            List.of(SeedChange.withDuration(9L, 120)), ChangeCause.MANUAL, 9L);

        // 只给了工期，起止是排程器补的：预览必须显式给出开始/完成，否则界面只看到「工期变了」
        assertThat(preview.items()).anySatisfy(item -> {
            assertThat(item.taskPk()).isEqualTo(9L);
            assertThat(item.field()).isEqualTo(ChangeField.DURATION_MINUTES);
            assertThat(item.after()).isEqualTo("120");
        });
        assertThat(preview.items()).anySatisfy(item -> {
            assertThat(item.taskPk()).isEqualTo(9L);
            assertThat(item.field()).isEqualTo(ChangeField.PLAN_FINISH);
        });

        service.apply(PLAN_ID, preview.previewToken(), true, 9L);

        Task after = taskRepo.findById(9L).orElseThrow();
        assertThat(after.planTime()).isNotNull();
        assertThat(after.duration().minutes()).isEqualTo(120);
    }

    @Test
    @DisplayName("S-43c：前身未排期的种子带时间 → 静默归一后仍被排期，来源与时间同时落库")
    void normalizedSeedWithUnscheduledPredecessorStillGetsWritten() {
        seedChain();
        taskRepo.save(unscheduledTask(8L));
        taskRepo.save(unscheduledTask(9L));
        depRepo.seed(1L, PLAN_ID, 8L, 9L, 0);

        PreviewResult preview = service.preview(PLAN_ID, List.of(
            SeedChange.withTime(9L, Instant.parse("2026-12-20T09:30:00Z"),
                Instant.parse("2026-12-20T10:30:00Z"))),
            ChangeCause.MANUAL, 9L);

        service.apply(PLAN_ID, preview.previewToken(), true, 9L);

        Task after = taskRepo.findById(9L).orElseThrow();
        // 前身未排期时按零工期节点处理：时间由正推给出（不保留人工 09:30）
        assertThat(after.planTime()).isNotNull();
        assertThat(after.planTime().start()).isNotEqualTo(Instant.parse("2026-12-20T09:30:00Z"));
        assertThat(after.timeSource()).isEqualTo(TimeSource.SCHEDULED);
        assertThat(changeSetRepo.findRecent(PLAN_ID, 10)).isNotEmpty();
    }

    private static Task unscheduledTask(long pk) {
        Task t = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), "未排期任务" + pk, null,
            WbsCode.root((int) pk), (int) pk);
        t.restoreIdentity(pk, 0);
        return t;
    }

    private void seedChain() {
        Task a = task(1L, "任务A", "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z");
        Task b = task(2L, "任务B", "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        taskRepo.save(a);
        taskRepo.save(b);
        depRepo.seed(1L, PLAN_ID, 1L, 2L, 0);
    }

    private static Task task(long pk, String name, String start, String finish) {
        Task t = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), name, null,
            WbsCode.root((int) pk), (int) pk);
        t.restoreIdentity(pk, 0);
        t.changeTime(TimeRange.of(Instant.parse(start), Instant.parse(finish)),
            ChangeCause.MANUAL, true);
        return t;
    }

    private static Plan buildPlan() {
        Plan p = Plan.create("P-1", "预览测试计划", "B-1",
            TimeRange.of(PROJECT_START, PROJECT_START.plusSeconds(86400 * 3)), CALENDAR_ID);
        p.restoreIdentity(PLAN_ID, PlanStatus.DRAFT, 1L);
        return p;
    }

    private static PlanCalendar buildCalendar() {
        PlanCalendar cal = PlanCalendar.continuous(PLAN_ID, "7×24");
        cal.restoreIdentity(CALENDAR_ID);
        return cal;
    }

    private static PlanRepository planRepo(Plan plan) {
        return id -> PLAN_ID.equals(id) ? Optional.of(plan) : Optional.empty();
    }

    private static PlanCalendarRepository calendarRepo(PlanCalendar calendar) {
        return new PlanCalendarRepository() {
            @Override
            public Optional<PlanCalendar> findById(Long calendarId) {
                return CALENDAR_ID.equals(calendarId) ? Optional.of(calendar) : Optional.empty();
            }

            @Override
            public List<PlanCalendar> findByPlan(Long planId) {
                return PLAN_ID.equals(planId) ? List.of(calendar) : List.of();
            }
        };
    }
}
