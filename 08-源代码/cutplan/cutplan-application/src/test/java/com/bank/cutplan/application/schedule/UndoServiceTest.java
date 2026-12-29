package com.bank.cutplan.application.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.schedule.domain.model.ChangeField;
import com.bank.cutplan.schedule.domain.model.ChangeItem;
import com.bank.cutplan.schedule.domain.model.ChangeSet;
import com.bank.cutplan.schedule.domain.repository.InMemoryChangeSetRepository;
import com.bank.cutplan.schedule.domain.repository.InMemoryPreviewStore;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ClockSupport;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditAction;
import com.bank.cutplan.shared.audit.InMemoryAuditLogRepository;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.repository.InMemoryDependencyRepository;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import com.bank.cutplan.task.domain.repository.ScheduleUpdate;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-S2-11：多级撤销。
 *
 * <p>验收点逐条对应：连续回退 3 步、超出步数拒绝、跨越他人变更可回退并提示、
 * 版本冲突整次失败、预览过期重取。
 */
class UndoServiceTest {

    private static final Long PLAN_ID = 1L;
    private static final Duration PREVIEW_TTL = Duration.ofMinutes(3);
    private static final Long CALENDAR_ID = 77L;

    private InMemoryTaskRepository taskRepo;
    private InMemoryChangeSetRepository changeSetRepo;
    private InMemoryPreviewStore<com.bank.cutplan.schedule.domain.model.UndoTicket> ticketStore;
    private InMemoryAuditLogRepository auditLog;
    private InMemoryDependencyRepository depRepo;
    private UndoService service;
    private Clock originalClock;

    @BeforeEach
    void setUp() {
        originalClock = ClockSupport.clock();
        taskRepo = new InMemoryTaskRepository();
        changeSetRepo = new InMemoryChangeSetRepository();
        ticketStore = new InMemoryPreviewStore<>();
        auditLog = new InMemoryAuditLogRepository();
        depRepo = new InMemoryDependencyRepository();
        service = newService(20);
    }

    @AfterEach
    void tearDown() {
        ClockSupport.install(originalClock);
    }

    // ------------------------------------------------------------------
    // 用例
    // ------------------------------------------------------------------

    @Test
    @DisplayName("连续回退 3 步：每一步都回到该步之前的值，版本继续往前走")
    void undoThreeStepsInARow() {
        seedTask(1L, 1, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        seedTask(2L, 1, "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z");
        seedTask(3L, 1, "2026-12-20T12:00:00Z", "2026-12-20T13:00:00Z");
        ChangeSet first = recordChange(1L, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z",
            "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z", 1);
        ChangeSet second = recordChange(2L, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z",
            "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z", 1);
        ChangeSet third = recordChange(3L, "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z",
            "2026-12-20T12:00:00Z", "2026-12-20T13:00:00Z", 1);

        UndoResult r3 = undoOnce(third.id());
        UndoResult r2 = undoOnce(second.id());
        UndoResult r1 = undoOnce(first.id());

        assertThat(r3.undoneChangeSetId()).isEqualTo(third.id());
        assertThat(r2.undoneChangeSetId()).isEqualTo(second.id());
        assertThat(r1.undoneChangeSetId()).isEqualTo(first.id());
        // 三步都回退后，各任务回到最初的开始时刻
        assertThat(taskRepo.findById(1L).orElseThrow().planTime().start())
            .isEqualTo(Instant.parse("2026-12-20T09:00:00Z"));
        assertThat(taskRepo.findById(2L).orElseThrow().planTime().start())
            .isEqualTo(Instant.parse("2026-12-20T10:00:00Z"));
        assertThat(taskRepo.findById(3L).orElseThrow().planTime().start())
            .isEqualTo(Instant.parse("2026-12-20T11:00:00Z"));
        // 被撤销的变更集仍在，审计链只增不改
        assertThat(changeSetRepo.findById(first.id())).isPresent();
        assertThat(auditLog.countOf(AuditAction.UNDO)).isEqualTo(3);
    }

    @Test
    @DisplayName("超出可撤销步数：窗口外的历史拒绝回退")
    void exceedingMaxStepsIsRejected() {
        service = newService(2);
        seedTask(1L, 1, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        seedTask(2L, 1, "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z");
        seedTask(3L, 1, "2026-12-20T12:00:00Z", "2026-12-20T13:00:00Z");
        ChangeSet first = recordChange(1L, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z",
            "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z", 1);
        ChangeSet second = recordChange(2L, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z",
            "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z", 1);
        ChangeSet third = recordChange(3L, "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z",
            "2026-12-20T12:00:00Z", "2026-12-20T13:00:00Z", 1);

        undoOnce(third.id());
        undoOnce(second.id());

        // 第一步已滑出「最近 2 步」的窗口
        assertThatThrownBy(() -> service.preview(PLAN_ID, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30402);
        assertThat(changeSetRepo.findById(first.id()).orElseThrow().isUndone()).isFalse();
    }

    @Test
    @DisplayName("跨他人变更可回退，但预览要提示「之后还有 N 次修订」")
    void interveningChangesAreReported() {
        seedTask(1L, 1, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        seedTask(2L, 1, "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z");
        ChangeSet mine = recordChange(1L, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z",
            "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z", 1);
        ChangeSet others = recordChange(2L, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z",
            "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z", 1);

        // 先回退别人的那一步，栈顶就变成我自己的那一步
        undoOnce(others.id());

        UndoPreview preview = service.preview(PLAN_ID, 9L);

        assertThat(preview.changeSetId()).isEqualTo(mine.id());
        assertThat(preview.interveningCount()).isEqualTo(1);
        assertThat(preview.operatorId()).isEqualTo(9L);
        assertThat(preview.affectedCount()).isEqualTo(1);
        assertThat(preview.items()).hasSize(2);
    }

    @Test
    @DisplayName("版本冲突整次失败：原变更之后有人改过任务，一个字段都不回退")
    void versionDriftFailsEverything() {
        seedTask(1L, 1, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        ChangeSet set = recordChange(1L, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z",
            "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z", 1);
        UndoPreview preview = service.preview(PLAN_ID, 9L);
        // 模拟「预览之后有人改了同一个任务」
        Task task = taskRepo.findById(1L).orElseThrow();
        task.restoreIdentity(task.id(), task.version() + 1);

        assertThatThrownBy(() -> service.undo(PLAN_ID, preview.previewToken(),
            set.id(), true, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30403);

        assertThat(taskRepo.findById(1L).orElseThrow().planTime().start())
            .isEqualTo(Instant.parse("2026-12-20T10:00:00Z"));
        assertThat(changeSetRepo.findById(set.id()).orElseThrow().isUndone()).isFalse();
    }

    @Test
    @DisplayName("操作人为空或非法：拒绝 —— 撤销同样要记是谁做的")
    void undoRequiresOperator() {
        assertThatThrownBy(() -> service.undo(PLAN_ID, "any-token", 1L, true, null))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10001);
        assertThatThrownBy(() -> service.undo(PLAN_ID, "any-token", 1L, true, 0L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10001);
    }

    @Test
    @DisplayName("原变更集已被删除：报 E30404 而不是 NPE（历史清理后仍可能点到预览）")
    void missingChangeSet() {
        com.bank.cutplan.schedule.domain.model.UndoTicket ticket = new com.bank.cutplan.schedule.domain.model.UndoTicket(PLAN_ID, 987_654L, List.of(),
            java.util.Map.of(), java.time.Instant.now());
        ticketStore.put("undo:" + PLAN_ID, "t-missing", ticket,
            java.time.Duration.ofMinutes(5));

        assertThatThrownBy(() -> service.undo(PLAN_ID, "t-missing", 987_654L, true, 9L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30404);
    }

    @Test
    @DisplayName("受影响任务已被删除：报 E30403「已被删除」，与「已被修改」分开说")
    void deletedTaskBlocksUndo() {
        ChangeSet orphan = recordChange(1L, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z",
            "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z", 1);
        com.bank.cutplan.schedule.domain.model.UndoTicket ticket = new com.bank.cutplan.schedule.domain.model.UndoTicket(PLAN_ID, orphan.id(),
            List.of(new com.bank.cutplan.schedule.domain.model.PreviewItem(404L, "000404",
                com.bank.cutplan.schedule.domain.model.ChangeField.PLAN_START,
                null, "2026-12-20T10:00:00Z")),
            java.util.Map.of(404L, 0), java.time.Instant.now());
        ticketStore.put("undo:" + PLAN_ID, "t-deleted", ticket,
            java.time.Duration.ofMinutes(5));

        assertThatThrownBy(() -> service.undo(PLAN_ID, "t-deleted", orphan.id(), true, 9L))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                BusinessException be = (BusinessException) e;
                assertThat(be.code()).isEqualTo(ErrorCode.E30403);
                assertThat(be.renderMessage()).contains("删除");
            });
    }

    @DisplayName("预览过期要重取：令牌失效后提交报过期")
    void expiredTicketMustBeRefreshed() {
        ClockSupport.install(Clock.fixed(Instant.parse("2026-12-20T00:00:00Z"), ZoneOffset.UTC));
        seedTask(1L, 1, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        ChangeSet set = recordChange(1L, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z",
            "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z", 1);
        UndoPreview preview = service.preview(PLAN_ID, 9L);

        ClockSupport.install(Clock.fixed(Instant.parse("2026-12-20T00:03:00Z"), ZoneOffset.UTC));

        assertThatThrownBy(() -> service.undo(PLAN_ID, preview.previewToken(),
            set.id(), true, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30410);
    }

    @Test
    @DisplayName("未确认不回退：缺 confirmed 直接拒绝")
    void withoutConfirmationNothingHappens() {
        seedTask(1L, 1, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        ChangeSet set = recordChange(1L, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z",
            "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z", 1);
        UndoPreview preview = service.preview(PLAN_ID, 9L);

        assertThatThrownBy(() -> service.undo(PLAN_ID, preview.previewToken(),
            set.id(), false, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30411);
    }

    @Test
    @DisplayName("预览与提交不一致：换一个变更集提交直接拒绝")
    void mismatchedChangeSetIsRejected() {
        seedTask(1L, 1, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        seedTask(2L, 1, "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z");
        ChangeSet first = recordChange(1L, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z",
            "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z", 1);
        recordChange(2L, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z",
            "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z", 1);
        UndoPreview preview = service.preview(PLAN_ID, 9L);

        // 预览指向的是栈顶（第二笔），提交却指定了第一笔
        assertThat(preview.changeSetId()).isNotEqualTo(first.id());
        assertThatThrownBy(() -> service.undo(PLAN_ID, preview.previewToken(),
            first.id(), true, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30412);
    }

    @Test
    @DisplayName("没有可撤销的变更：直接拒绝")
    void nothingToUndo() {
        assertThatThrownBy(() -> service.preview(PLAN_ID, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30404);
    }

    @Test
    @DisplayName("回退生成新变更集：原变更被标记为已撤销，两者都在")
    void undoCreatesNewChangeSet() {
        seedTask(1L, 1, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        ChangeSet original = recordChange(1L, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z",
            "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z", 1);

        UndoResult result = undoOnce(original.id());

        ChangeSet undoSet = changeSetRepo.findById(result.undoChangeSetId()).orElseThrow();
        assertThat(undoSet.cause()).isEqualTo(ChangeCause.UNDO);
        assertThat(undoSet.reversedFrom()).isEqualTo(original.id());
        assertThat(changeSetRepo.findById(original.id()).orElseThrow().isUndone()).isTrue();
    }

    @Test
    @DisplayName("只改了工期的变更：回退把工期写回旧值，时间不动")
    void durationOnlyChangeIsRestored() {
        seedTask(1L, 1, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        Task task = taskRepo.findById(1L).orElseThrow();
        task.changeDuration(com.bank.cutplan.task.domain.model.Duration.ofMinutes(120), DurationUnit.MINUTE);
        taskRepo.save(task);
        int version = taskRepo.findById(1L).orElseThrow().version();
        ChangeSet set = ChangeSet.record(PLAN_ID, ChangeCause.MANUAL, null, 9L, List.of(
            ChangeItem.ofDuration(1L,
                Duration.ofMinutes(120), Duration.ofMinutes(180),
                version)));
        changeSetRepo.save(set);
        // 变更集里只有工期一项：不会进 starts/finishes，回退必须靠 durations 这一支
        task = taskRepo.findById(1L).orElseThrow();
        task.changeDuration(com.bank.cutplan.task.domain.model.Duration.ofMinutes(180), DurationUnit.MINUTE);
        taskRepo.save(task);

        undoOnce(set.id());

        Task undone = taskRepo.findById(1L).orElseThrow();
        assertThat(undone.duration().minutes()).isEqualTo(120);
        assertThat(undone.planTime().start()).isEqualTo(Instant.parse("2026-12-20T10:00:00Z"));
        assertThat(undone.version()).isEqualTo(version + 1);
    }

    @Test
    @DisplayName("L-81 修复：回退「首次排程」必须把计划时间清空，而不是报成功却留着时间")
    void undoOfFirstScheduleClearsTime() {
        // 首次排程：before=null、after=有值。撤销要回到「未排程」。
        seedTask(1L, 1, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        ChangeSet set = ChangeSet.record(PLAN_ID, ChangeCause.MANUAL, null, 9L, List.of(
            ChangeItem.ofTime(1L, ChangeField.PLAN_START, null,
                Instant.parse("2026-12-20T10:00:00Z"), 1),
            ChangeItem.ofTime(1L, ChangeField.PLAN_FINISH, null,
                Instant.parse("2026-12-20T11:00:00Z"), 1)));
        changeSetRepo.save(set);

        UndoResult result = undoOnce(set.id());

        Task undone = taskRepo.findById(1L).orElseThrow();
        // 时间真的没了，版本往前走一格（乐观锁凭据必须变，否则下一次撤销又会命中旧版本）
        assertThat(undone.planTime()).isNull();
        assertThat(undone.version()).isEqualTo(2);
        // 工期保留：工期是用户输入的工作量，不是排程产物
        assertThat(undone.duration().minutes()).isEqualTo(60);
        // 审计链完整：原变更标记已撤销，另有一笔 UNDO 变更集
        assertThat(changeSetRepo.findById(set.id()).orElseThrow().isUndone()).isTrue();
        assertThat(changeSetRepo.findById(result.undoChangeSetId()).orElseThrow().cause())
            .isEqualTo(ChangeCause.UNDO);
    }

    @Test
    @DisplayName("L-81 边界：只有一端旧值为 null（数据自相矛盾）整批拒，不挑一端硬写")
    void undoWithHalfNullTimeIsRejected() {
        seedTask(1L, 1, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        ChangeSet set = ChangeSet.record(PLAN_ID, ChangeCause.MANUAL, null, 9L, List.of(
            ChangeItem.ofTime(1L, ChangeField.PLAN_START, null,
                Instant.parse("2026-12-20T10:00:00Z"), 1)));
        changeSetRepo.save(set);

        assertThatThrownBy(() -> undoOnce(set.id()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30403);

        // 一个字段都没回退：开始时刻保持原值，任务也没被标记成已撤销
        assertThat(taskRepo.findById(1L).orElseThrow().planTime().start())
            .isEqualTo(Instant.parse("2026-12-20T10:00:00Z"));
        assertThat(changeSetRepo.findById(set.id()).orElseThrow().isUndone()).isFalse();
    }

    @Test
    @DisplayName("可撤销步数配成 0：构造即拒 —— 配错了会让撤销栈永久不可用，且报错要指出实际值")
    void rejectsNonPositiveMaxSteps() {
        assertThatThrownBy(() -> newService(0))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("undo.max_steps")
            .hasMessageContaining("0");
    }

    @Test
    @DisplayName("令牌不存在（过期或已用过）：报 E30410「预览已失效」，不能让用户以为撤销失败是别的原因")
    void expiredTokenReportsE30410() {
        assertThatThrownBy(() -> service.undo(PLAN_ID, "not-a-token", 1L, true, 9L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30410);
    }

    @Test
    @DisplayName("撤销到「未排程」任务：只有工期项的变更集也能回退，parse 拿到空串时按 null 处理不抛异常")
    void undoDurationOnlyOnUnscheduledTask() {
        // 任务从未排过时间：planTime 为 null。变更集只有工期项（before=null、after=90）。
        Task bare = Task.create(PLAN_ID, TaskId.ofSequence(99), "空任务", null,
            WbsCode.root(99), 99);
        bare.restoreIdentity(99L, 3);
        bare.changeDuration(com.bank.cutplan.task.domain.model.Duration.ofMinutes(90),
            DurationUnit.MINUTE);
        taskRepo.save(bare);
        ChangeSet set = ChangeSet.record(PLAN_ID, ChangeCause.MANUAL, null, 9L, List.of(
            ChangeItem.ofDuration(99L, null, java.time.Duration.ofMinutes(90), 3)));
        changeSetRepo.save(set);

        UndoResult result = undoOnce(set.id());

        Task undone = taskRepo.findById(99L).orElseThrow();
        // 时间本就没有，回退后仍是「未排程」；版本往前走（换成了清空分支）
        assertThat(undone.planTime()).isNull();
        assertThat(undone.version()).isEqualTo(4);
        assertThat(changeSetRepo.findById(result.undoChangeSetId())).isPresent();
    }

    @Test
    @DisplayName("S-03b：撤销回退后按落库后的真实时间刷新 is_critical/total_float（L-83）")
    void undoRefreshesDerivedFields() {
        // A→B、A→C、C→D；回退把 D 的完成时间提前 1 小时 ⇒ D 变关键，B 仍非关键 TF=60
        seedTask(1L, 1, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z");
        seedTask(2L, 1, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        seedTask(3L, 1, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        seedTask(4L, 1, "2026-12-20T12:00:00Z", "2026-12-20T13:00:00Z");
        depRepo.seed(1L, PLAN_ID, 1L, 2L, 0);
        depRepo.seed(2L, PLAN_ID, 1L, 3L, 0);
        depRepo.seed(3L, PLAN_ID, 3L, 4L, 0);
        // 上一轮留下的旧标记：B 被标成关键，必须被整行覆盖抹掉
        taskRepo.updateDerivedBatch(List.of(
            new TaskRepository.DerivedUpdate(2L, true, 0)), 9L);
        // 这一笔把 D 整段从 11:00–12:00 推到 12:00–13:00（工期不变 60）；
        // 撤销回到 11:00–12:00 ⇒ D 重新成为关键任务，B 让出关键（TF=60）
        ChangeSet set = recordChange(4L, "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z",
            "2026-12-20T12:00:00Z", "2026-12-20T13:00:00Z", 1);

        undoOnce(set.id());

        assertThat(taskRepo.derivedFlags().get(1L).critical()).isTrue();
        assertThat(taskRepo.derivedFlags().get(1L).totalFloatMinutes()).isZero();
        assertThat(taskRepo.derivedFlags().get(2L).critical()).isFalse();
        assertThat(taskRepo.derivedFlags().get(2L).totalFloatMinutes()).isEqualTo(60);
        assertThat(taskRepo.derivedFlags().get(4L).critical()).isTrue();
    }

    @Test
    @DisplayName("S-43d：写回时库只落了部分行（校验通过后并发改动）→ 报 E30403，不标已撤销、不记撤销审计、不刷派生字段")
    void partialWriteIsRejected() {
        // 库只写回第一行：模拟「版本校验之后、批量写回之前」有人改了另一行（数据库行数少于待写行数）
        taskRepo = new HalfWritingTaskRepository();
        service = newService(20);
        seedTask(1L, 1, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        seedTask(2L, 1, "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z");
        // 故意留一个错的旧标记（无依赖 ⇒ 刷新后必然为 false）：刷新若被调到就会把它抹掉
        taskRepo.updateDerivedBatch(List.of(
            new TaskRepository.DerivedUpdate(1L, true, 0)), 9L);
        ChangeSet set = ChangeSet.record(PLAN_ID, ChangeCause.MANUAL, null, 9L, List.of(
            ChangeItem.ofTime(1L, ChangeField.PLAN_START,
                Instant.parse("2026-12-20T09:00:00Z"), Instant.parse("2026-12-20T10:00:00Z"), 1),
            ChangeItem.ofTime(1L, ChangeField.PLAN_FINISH,
                Instant.parse("2026-12-20T10:00:00Z"), Instant.parse("2026-12-20T11:00:00Z"), 1),
            ChangeItem.ofTime(2L, ChangeField.PLAN_START,
                Instant.parse("2026-12-20T10:00:00Z"), Instant.parse("2026-12-20T11:00:00Z"), 1),
            ChangeItem.ofTime(2L, ChangeField.PLAN_FINISH,
                Instant.parse("2026-12-20T11:00:00Z"), Instant.parse("2026-12-20T12:00:00Z"), 1)));
        changeSetRepo.save(set);
        UndoPreview preview = service.preview(PLAN_ID, 9L);

        assertThatThrownBy(() -> service.undo(PLAN_ID, preview.previewToken(), set.id(), true, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30403);

        // 未走「撤销成功」的收尾：原变更集未标已撤销、没有撤销审计、派生字段仍是旧标记
        assertThat(changeSetRepo.findById(set.id()).orElseThrow().isUndone()).isFalse();
        assertThat(auditLog.countOf(AuditAction.UNDO)).isZero();
        assertThat(taskRepo.derivedFlags().get(1L).critical()).isTrue();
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

    private UndoService newService(int maxSteps) {
        Plan plan = Plan.create("P-1", "撤销测试计划", "B-1",
            TimeRange.of(Instant.parse("2026-12-20T09:00:00Z"),
                Instant.parse("2026-12-23T09:00:00Z")), CALENDAR_ID);
        plan.restoreIdentity(PLAN_ID, PlanStatus.DRAFT, 1L);
        PlanRepositoryStub planRepo = new PlanRepositoryStub(plan);
        com.bank.cutplan.plan.domain.PlanCalendar cal =
            com.bank.cutplan.plan.domain.PlanCalendar.continuous(PLAN_ID, "7×24");
        cal.restoreIdentity(CALENDAR_ID);
        PlanCalendarRepository calendarRepo = new PlanCalendarRepository() {
            @Override
            public java.util.Optional<com.bank.cutplan.plan.domain.PlanCalendar> findById(
                Long calendarId) {
                return CALENDAR_ID.equals(calendarId)
                    ? java.util.Optional.of(cal) : java.util.Optional.empty();
            }

            @Override
            public List<com.bank.cutplan.plan.domain.PlanCalendar> findByPlan(Long planId) {
                return PLAN_ID.equals(planId) ? List.of(cal) : List.of();
            }
        };
        return new UndoService(changeSetRepo, taskRepo, ticketStore, auditLog,
            new DerivedFieldRefresher(taskRepo, depRepo, planRepo, calendarRepo),
            maxSteps, PREVIEW_TTL);
    }

    /** 计划仓库替身：只认 PLAN_ID，避免为一条用例引入完整计划模块夹具。 */
    private record PlanRepositoryStub(Plan plan)
        implements com.bank.cutplan.plan.domain.repository.PlanRepository {
        @Override
        public java.util.Optional<Plan> findById(Long id) {
            return PLAN_ID.equals(id) ? java.util.Optional.of(plan) : java.util.Optional.empty();
        }
    }

    /** 预览 + 确认，模拟一次完整的回退。 */
    private UndoResult undoOnce(Long changeSetId) {
        UndoPreview preview = service.preview(PLAN_ID, 9L);
        return service.undo(PLAN_ID, preview.previewToken(), changeSetId, true, 9L);
    }

    private void seedTask(long pk, int version, String start, String finish) {
        Task task = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), "T" + pk, null,
            WbsCode.root((int) pk), (int) pk);
        task.restoreIdentity(pk, version);
        task.changeTime(TimeRange.of(Instant.parse(start), Instant.parse(finish)),
            ChangeCause.MANUAL, true);
        taskRepo.save(task);
    }

    /** 记一笔变更：把某个任务的开始/完成从旧值改到新值。 */
    private ChangeSet recordChange(long taskPk, String beforeStart, String beforeFinish,
                                   String afterStart, String afterFinish, int afterVersion) {
        ChangeSet set = ChangeSet.record(PLAN_ID, ChangeCause.MANUAL, null, 9L, List.of(
            ChangeItem.ofTime(taskPk, ChangeField.PLAN_START,
                Instant.parse(beforeStart), Instant.parse(afterStart), afterVersion),
            ChangeItem.ofTime(taskPk, ChangeField.PLAN_FINISH,
                Instant.parse(beforeFinish), Instant.parse(afterFinish), afterVersion)));
        changeSetRepo.save(set);
        return set;
    }
}
