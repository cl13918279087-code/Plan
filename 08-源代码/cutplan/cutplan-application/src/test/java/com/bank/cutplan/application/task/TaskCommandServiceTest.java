package com.bank.cutplan.application.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.WorkPeriod;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.TimeSource;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TaskSnapshot;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.repository.InMemoryDependencyRepository;
import com.bank.cutplan.task.domain.repository.InMemoryEditLockStore;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import com.bank.cutplan.task.domain.repository.TaskIdSequenceRepository;
import com.bank.cutplan.task.domain.repository.TaskIdVoidRepository;
import com.bank.cutplan.task.domain.service.TaskIdGenerator;
import com.bank.cutplan.task.domain.service.WbsOrchestrator;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * 任务命令服务单测（T-S1-09）。
 *
 * <p>这些用例刻意不碰数据库：应用层要验证的是"顺序与门禁"，
 * 而不是 SQL 是否写对。SQL 由 {@code MyBatisTaskRepositoryIT} 对真库验证。
 */
class TaskCommandServiceTest {

    /** 审计替身（S-08e）：记录任务约束/锁定变更的操作人。 */
    private final java.util.List<com.bank.cutplan.shared.audit.AuditEntry> audits =
        new java.util.ArrayList<>();
    private final com.bank.cutplan.shared.audit.AuditLogRepository testAuditLog =
        new com.bank.cutplan.shared.audit.AuditLogRepository() {
            @Override
            public void write(com.bank.cutplan.shared.audit.AuditEntry entry) {
                audits.add(entry);
            }

            @Override
            public java.util.Optional<Long> latestOperator(Long planId, String targetType,
                                                           String targetId, String field) {
                return java.util.Optional.empty();
            }
        };

    private static final Long PLAN_ID = 100L;
    private static final Long OPERATOR = 9001L;
    private static final Instant T0 = Instant.parse("2026-12-20T00:00:00Z");

    private InMemoryTaskRepository taskRepo;
    private InMemoryDependencyRepository depRepo;
    private FakePlanRepository planRepo;
    private InMemoryEditLockStore lockStore;
    private TaskCommandService service;
    private long seq;

    @BeforeEach
    void setUp() {
        taskRepo = new InMemoryTaskRepository();
        depRepo = new InMemoryDependencyRepository();
        planRepo = new FakePlanRepository(plan(PLAN_ID, PlanStatus.DRAFT));
        seq = 0;
        TaskIdSequenceRepository sequenceRepo = new TaskIdSequenceRepository() {
            @Override
            public long nextValue() {
                return ++seq;
            }

            @Override
            public long currentValue() {
                return seq;
            }

            @Override
            public void resetTo(long value) {
                seq = value;
            }

            @Override
            public void advanceTo(long value) {
                if (value > seq) {
                    seq = value;
                }
            }
        };
        TaskIdVoidRepository voidRepo = new TaskIdVoidRepository() {
            private final Set<String> voided = new HashSet<>();

            @Override
            public boolean exists(String taskId) {
                return voided.contains(taskId);
            }

            @Override
            public void insert(String taskId, Long planId, Long operatorId, String reason) {
                voided.add(taskId);
            }
        };
        TaskIdGenerator generator = new TaskIdGenerator(sequenceRepo, voidRepo, taskRepo);
        lockStore = new InMemoryEditLockStore();
        service = new TaskCommandService(taskRepo, planRepo, generator,
            new WbsOrchestrator(taskRepo),
            new EditLockService(lockStore, taskRepo), testAuditLog,
            new TaskSchedulePorts(lunchCalendarRepo(), depRepo));
    }

    /** 工作日历：周一至周五 09:00–12:00 + 13:00–17:00（带午休，用于验证完成时间按时历跟随）。 */
    private static PlanCalendarRepository lunchCalendarRepo() {
        PlanCalendar cal = PlanCalendar.create(PLAN_ID, "午休日历", 480,
            List.of(1, 2, 3, 4, 5),
            List.of(new WorkPeriod(LocalTime.of(9, 0), LocalTime.of(12, 0)),
                new WorkPeriod(LocalTime.of(13, 0), LocalTime.of(17, 0))),
            List.of());
        cal.restoreIdentity(1L);
        return new PlanCalendarRepository() {
            @Override
            public Optional<PlanCalendar> findById(Long calendarId) {
                return Long.valueOf(1L).equals(calendarId) ? Optional.of(cal) : Optional.empty();
            }

            @Override
            public List<PlanCalendar> findByPlan(Long planId) {
                return List.of(cal);
            }
        };
    }

    @Nested
    @DisplayName("A-02 新建")
    class Create {

        @Test
        @DisplayName("顶级任务：WBS 直接从 1 开始，编号 6 位补零")
        void createRoot() {
            TaskCommandService.TaskCreated created =
                service.create(cmd(null, "顶级任务"), OPERATOR);

            assertThat(created.wbsCode()).isEqualTo("1");
            assertThat(created.taskId()).isEqualTo("000001");
            Task saved = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(saved.sortNo()).isEqualTo(1);
            assertThat(saved.version()).isZero();
        }

        @Test
        @DisplayName("第二个顶级任务排到 2，且 WBS 跟随")
        void createSecondRoot() {
            service.create(cmd(null, "一"), OPERATOR);
            TaskCommandService.TaskCreated second = service.create(cmd(null, "二"), OPERATOR);

            assertThat(second.wbsCode()).isEqualTo("2");
        }

        @Test
        @DisplayName("子任务 WBS 拼接父前缀，且父节点被标记为汇总")
        void createChild() {
            TaskCommandService.TaskCreated parent = service.create(cmd(null, "父"), OPERATOR);
            TaskCommandService.TaskCreated child =
                service.create(cmd(parent.taskPk(), "子"), OPERATOR);

            assertThat(child.wbsCode()).isEqualTo("1.1");
            Task parentTask = taskRepo.findById(parent.taskPk()).orElseThrow();
            assertThat(parentTask.isSummary()).isTrue();
        }

        @Test
        @DisplayName("父任务不存在 → E30222")
        void parentMissing() {
            assertThatThrownBy(() -> service.create(cmd(404L, "孤儿子"), OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30222);
        }

        @Test
        @DisplayName("父任务属于别的计划 → E30201")
        void parentInOtherPlan() {
            Long otherPlan = 200L;
            planRepo.put(plan(otherPlan, PlanStatus.DRAFT));
            TaskCommandService.TaskCreated foreign =
                service.create(new CreateTaskCommand(otherPlan, null, "别家", null, null,
                    null, null, null, null, false, null, null, null, null, null), OPERATOR);

            assertThatThrownBy(() -> service.create(cmd(foreign.taskPk(), "串门"), OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30201);
        }

        @Test
        @DisplayName("挂到里程碑下 → E30209")
        void parentIsMilestone() {
            TaskCommandService.TaskCreated root = service.create(cmd(null, "里程碑"), OPERATOR);
            Task milestone = taskRepo.findById(root.taskPk()).orElseThrow();
            milestone.markMilestone(true);
            taskRepo.save(milestone);

            assertThatThrownBy(() -> service.create(cmd(root.taskPk(), "挂不上"), OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30209);
        }

        @Test
        @DisplayName("名称空白 → E10001，且不消耗编号")
        void blankNameDoesNotBurnId() {
            assertThatThrownBy(() -> service.create(cmd(null, "  "), OPERATOR))
                .isInstanceOf(BusinessException.class);
            assertThat(seq).isZero();

            TaskCommandService.TaskCreated created = service.create(cmd(null, "正常"), OPERATOR);
            assertThat(created.taskId()).isEqualTo("000001");
        }

        @Test
        @DisplayName("里程碑带非零工期 → E30205")
        void milestoneWithDuration() {
            CreateTaskCommand bad = new CreateTaskCommand(PLAN_ID, null, "里程碑", null, null,
                30, DurationUnit.MINUTE, null, null, true, null, null, null, null, null);

            assertThatThrownBy(() -> service.create(bad, OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30205);
        }

        @Test
        @DisplayName("只给开始不给结束 → E30225")
        void halfTimeRange() {
            CreateTaskCommand bad = new CreateTaskCommand(PLAN_ID, null, "半截", null, null,
                null, null, null, null, false, null, T0, null, null, null);

            assertThatThrownBy(() -> service.create(bad, OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30225);
        }

        @Test
        @DisplayName("已归档计划不允许新增 → E30212")
        void archivedPlanBlocked() {
            planRepo.put(plan(PLAN_ID, PlanStatus.ARCHIVED));

            assertThatThrownBy(() -> service.create(cmd(null, "迟到"), OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30212);
        }

        @Test
        @DisplayName("手工指定编号：已占用 → E30103")
        void manualIdTaken() {
            service.create(cmd(null, "先来的"), OPERATOR);
            CreateTaskCommand dup = new CreateTaskCommand(PLAN_ID, null, "撞号", null, null,
                null, null, null, null, false, "000001", null, null, null, null);

            assertThatThrownBy(() -> service.create(dup, OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30103);
        }
    }

    @Nested
    @DisplayName("A-03 更新")
    class Update {

        @Test
        @DisplayName("改名与改工期生效，版本不变（内存仓储不模拟递增）")
        void updateNameAndDuration() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "旧名"), OPERATOR);

            service.update(created.taskPk(), new UpdateTaskCommand(0, "新名", 90,
                DurationUnit.MINUTE, null, null, null, null, null, false, null, null));

            Task task = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(task.name()).isEqualTo("新名");
            assertThat(task.duration().minutes()).isEqualTo(90);
        }

        @Test
        @DisplayName("版本不匹配 → E30220，且不改任何字段")
        void versionMismatch() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "旧名"), OPERATOR);

            assertThatThrownBy(() -> service.update(created.taskPk(),
                new UpdateTaskCommand(99, "新名", null, null, null, null, null, null, null,
                    false, null, null)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30220);

            assertThat(taskRepo.findById(created.taskPk()).orElseThrow().name()).isEqualTo("旧名");
        }

        @Test
        @DisplayName("改时间时先算区间再算工期，工期不会被区间覆盖")
        void timeThenDuration() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);

            service.update(created.taskPk(), new UpdateTaskCommand(0, null, 120,
                DurationUnit.MINUTE, null, null, null, T0, T0.plusSeconds(7200), false, null, null));

            assertThat(taskRepo.findById(created.taskPk()).orElseThrow()
                .duration().minutes()).isEqualTo(120);
        }

        @Test
        @DisplayName("人工时间任务改工期：开始不动，完成时间按工作日历跟随（跨午休）")
        void manualDurationChangeMovesFinish() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            Instant start = Instant.parse("2026-12-21T03:30:00Z");   // 周一 11:30（当地）
            service.update(created.taskPk(), new UpdateTaskCommand(0, null, null, null, null,
                null, null, start, start.plusSeconds(3600), false, null, null), OPERATOR);

            service.update(created.taskPk(), new UpdateTaskCommand(0, null, 60,
                DurationUnit.MINUTE, null, null, null, null, null, false, null, null), OPERATOR);

            Task task = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(task.planTime().start()).as("开始是人工钉住的").isEqualTo(start);
            assertThat(task.planTime().finish()).as("跨午休顺延到 13:30")
                .isEqualTo(Instant.parse("2026-12-21T05:30:00Z"));
            assertThat(task.timeSource()).isEqualTo(TimeSource.MANUAL);
            assertThat(task.duration().minutes()).isEqualTo(60);
        }

        @Test
        @DisplayName("推算值任务改工期：不自行改完成时间（重排是重算的职责）")
        void scheduledDurationChangeLeavesFinishAlone() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            Instant start = Instant.parse("2026-12-21T03:30:00Z");
            TimeRange original = TimeRange.of(start, start.plusSeconds(1800));
            service.update(created.taskPk(), new UpdateTaskCommand(0, null, null, null, null,
                null, null, start, original.finish(), false, null, null), OPERATOR);
            Task manual = taskRepo.findById(created.taskPk()).orElseThrow();
            manual.markScheduledTime();
            taskRepo.save(manual);

            service.update(created.taskPk(), new UpdateTaskCommand(0, null, 60,
                DurationUnit.MINUTE, null, null, null, null, null, false, null, null), OPERATOR);

            Task task = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(task.planTime()).isEqualTo(original);
        }

        @Test
        @DisplayName("人工改时间：转 MSO 约束 + 标 MANUAL + 不打开 timeLocked（§4.26，S-13b）")
        void manualTimeBecomesMsoConstraint() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);

            service.update(created.taskPk(), new UpdateTaskCommand(0, null, null, null, null,
                null, null, T0, T0.plusSeconds(3600), false, null, null), OPERATOR);

            Task task = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(task.constraintType()).isEqualTo(ConstraintType.MSO);
            assertThat(task.constraintDate()).isEqualTo(T0);
            assertThat(task.timeSource()).isEqualTo(TimeSource.MANUAL);
            assertThat(task.timeSourceBy()).isEqualTo(OPERATOR);
            assertThat(task.timeSourceAt()).as("留痕时间戳必须落下").isNotNull();
            assertThat(task.isTimeLocked()).as("人工不是锁定").isFalse();
        }

        @Test
        @DisplayName("人工改时间写审计：constraint 与 timeSource 两键，操作人原样落下")
        void manualTimeAudited() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);

            service.update(created.taskPk(), new UpdateTaskCommand(0, null, null, null, null,
                null, null, T0, T0.plusSeconds(3600), false, null, null), OPERATOR);

            assertThat(audits).hasSize(1);
            com.bank.cutplan.shared.audit.AuditEntry e = audits.get(0);
            assertThat(e.operatorId()).isEqualTo(OPERATOR);
            assertThat(e.afterData()).containsOnlyKeys("constraint", "timeSource");
            assertThat(e.afterData()).containsEntry("timeSource", "manual");
        }

        @Test
        @DisplayName("只改工期不碰时间：不得平白转 MSO 或标 MANUAL")
        void durationOnlyKeepsSourceScheduled() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);

            service.update(created.taskPk(), new UpdateTaskCommand(0, null, 30,
                DurationUnit.MINUTE, null, null, null, null, null, false, null, null), OPERATOR);

            Task task = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(task.constraintType()).isEqualTo(ConstraintType.ASAP);
            assertThat(task.timeSource()).isEqualTo(TimeSource.SCHEDULED);
            assertThat(audits).isEmpty();
        }

        @Test
        @DisplayName("有前置依赖 → 人工指定起止被拒 E30230，任务一字段不改（§4.26 口径，S-13e）")
        void manualTimeRejectedWhenTaskHasPredecessor() {
            TaskCommandService.TaskCreated pred = service.create(cmd(null, "前置"), OPERATOR);
            TaskCommandService.TaskCreated succ = service.create(cmd(null, "后继"), OPERATOR);
            depRepo.save(Dependency.create(PLAN_ID, pred.taskPk(), succ.taskPk(), DepType.FS, 0));
            Task before = taskRepo.findById(succ.taskPk()).orElseThrow();

            assertThatThrownBy(() -> service.update(succ.taskPk(),
                new UpdateTaskCommand(0, null, null, null, null, null, null, T0,
                    T0.plusSeconds(3600), false, null, null), OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30230);

            Task after = taskRepo.findById(succ.taskPk()).orElseThrow();
            assertThat(after.planTime()).isEqualTo(before.planTime());
            assertThat(after.constraintType()).isEqualTo(ConstraintType.ASAP);
            assertThat(after.timeSource()).isEqualTo(TimeSource.SCHEDULED);
            assertThat(after.version()).isEqualTo(before.version());
            assertThat(audits).as("被拒的请求不得留审计").isEmpty();
        }

        @Test
        @DisplayName("入边前置已软删（存量孤儿边）不算前置 → 允许人工指定时间（S-109）")
        void manualTimeAllowedWhenOnlyOrphanEdgesRemain() {
            TaskCommandService.TaskCreated pred = service.create(cmd(null, "已删前置"), OPERATOR);
            TaskCommandService.TaskCreated succ = service.create(cmd(null, "后继"), OPERATOR);
            Task dead = taskRepo.findById(pred.taskPk()).orElseThrow();
            dead.markDeleted();
            taskRepo.save(dead);
            // 刻意不走 delete（S-100 会清边）：模拟历史遗留的孤儿边
            depRepo.save(Dependency.create(PLAN_ID, pred.taskPk(), succ.taskPk(), DepType.FS, 0));
            // 另一端根本已不在库（更旧的脏数据）
            depRepo.save(Dependency.create(PLAN_ID, 987654L, succ.taskPk(), DepType.FS, 0));

            service.update(succ.taskPk(), new UpdateTaskCommand(0, null, null, null, null,
                null, null, T0, T0.plusSeconds(3600), false, null, null), OPERATOR);

            Task after = taskRepo.findById(succ.taskPk()).orElseThrow();
            assertThat(after.constraintType()).isEqualTo(ConstraintType.MSO);
            assertThat(after.timeSource()).isEqualTo(TimeSource.MANUAL);
            assertThat(after.planTime().start()).isEqualTo(T0);
        }

        @Test
        @DisplayName("被拒后改名也不生效：拒绝发生在任何写入之前")
        void rejectHappensBeforeAnyMutation() {
            TaskCommandService.TaskCreated pred = service.create(cmd(null, "前置"), OPERATOR);
            TaskCommandService.TaskCreated succ = service.create(cmd(null, "后继"), OPERATOR);
            depRepo.save(Dependency.create(PLAN_ID, pred.taskPk(), succ.taskPk(), DepType.FS, 0));

            assertThatThrownBy(() -> service.update(succ.taskPk(),
                new UpdateTaskCommand(0, "改名", null, null, null, null, null, T0,
                    T0.plusSeconds(3600), false, null, null), OPERATOR))
                .isInstanceOf(BusinessException.class);

            assertThat(taskRepo.findById(succ.taskPk()).orElseThrow().name()).isEqualTo("后继");
        }

        @Test
        @DisplayName("有前置依赖但只改工期 → 不误伤，来源仍 SCHEDULED")
        void durationOnlyAllowedWithPredecessor() {
            TaskCommandService.TaskCreated pred = service.create(cmd(null, "前置"), OPERATOR);
            TaskCommandService.TaskCreated succ = service.create(cmd(null, "后继"), OPERATOR);
            depRepo.save(Dependency.create(PLAN_ID, pred.taskPk(), succ.taskPk(), DepType.FS, 0));

            service.update(succ.taskPk(), new UpdateTaskCommand(0, null, 45,
                DurationUnit.MINUTE, null, null, null, null, null, false, null, null), OPERATOR);

            Task task = taskRepo.findById(succ.taskPk()).orElseThrow();
            assertThat(task.duration().minutes()).isEqualTo(45);
            assertThat(task.timeSource()).isEqualTo(TimeSource.SCHEDULED);
        }

        @Test
        @DisplayName("有前置 + 只给一端 → 仍先报 E30225（协议错误优先于口径拒绝）")
        void halfTimeRangeStillWinsWithPredecessor() {
            TaskCommandService.TaskCreated pred = service.create(cmd(null, "前置"), OPERATOR);
            TaskCommandService.TaskCreated succ = service.create(cmd(null, "后继"), OPERATOR);
            depRepo.save(Dependency.create(PLAN_ID, pred.taskPk(), succ.taskPk(), DepType.FS, 0));

            assertThatThrownBy(() -> service.update(succ.taskPk(),
                new UpdateTaskCommand(0, null, null, null, null, null, null, T0, null,
                    false, null, null), OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30225);
        }

        @Test
        @DisplayName("只改结束时间 → E30225")
        void halfTimeRangeRejected() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);

            assertThatThrownBy(() -> service.update(created.taskPk(),
                new UpdateTaskCommand(0, null, null, null, null, null, null, null,
                    T0.plusSeconds(60), false, null, null)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30225);
        }

        @Test
        @DisplayName("版本冲突时 data 带服务端当前快照：前端靠它渲染三列对比")
        void versionMismatchCarriesServerSnapshot() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "旧名"), OPERATOR);

            assertThatThrownBy(() -> service.update(created.taskPk(),
                new UpdateTaskCommand(3, "我的新名", null, null, null, null, null, null, null,
                    false, null, null), OPERATOR))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).data())
                    .isInstanceOfSatisfying(TaskConflictPayload.class, payload -> {
                        // 基线是客户端提交的 3，当前是库里真实的 0
                        assertThat(payload.baseVersion()).isEqualTo(3);
                        assertThat(payload.currentVersion()).isZero();
                        assertThat(payload.current().name()).isEqualTo("旧名");
                        assertThat(payload.current().taskPk()).isEqualTo(created.taskPk());
                        assertThat(payload.current().wbsCode()).isEqualTo("1");
                    }));
        }

        @Test
        @DisplayName("他人持有编辑锁 → E30221，连版本比对都不做（先挡住白干）")
        void lockedByOtherRejectsUpdate() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            lockStore.tryAcquire(created.taskPk(), "7777", "别人",
                java.time.Duration.ofSeconds(30));

            assertThatThrownBy(() -> service.update(created.taskPk(),
                new UpdateTaskCommand(0, "我的新名", null, null, null, null, null, null, null,
                    false, null, null), OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30221);

            assertThat(taskRepo.findById(created.taskPk()).orElseThrow().name()).isEqualTo("任务");
        }

        @Test
        @DisplayName("自己持有编辑锁时保存必须放行")
        void ownLockAllowsUpdate() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "旧名"), OPERATOR);
            lockStore.tryAcquire(created.taskPk(), String.valueOf(OPERATOR), "自己",
                java.time.Duration.ofSeconds(30));

            service.update(created.taskPk(), new UpdateTaskCommand(0, "新名", null, null, null,
                null, null, null, null, false, null, null), OPERATOR);

            assertThat(taskRepo.findById(created.taskPk()).orElseThrow().name()).isEqualTo("新名");
        }
    }

    @Nested
    @DisplayName("A-04 删除")
    class Delete {

        @Test
        @DisplayName("删父任务连带子孙，返回真实删除数")
        void deleteSubtree() {
            TaskCommandService.TaskCreated root = service.create(cmd(null, "根"), OPERATOR);
            TaskCommandService.TaskCreated child = service.create(cmd(root.taskPk(), "子"), OPERATOR);
            service.create(cmd(child.taskPk(), "孙"), OPERATOR);

            int affected = service.delete(root.taskPk());

            assertThat(affected).isEqualTo(3);
            assertThat(taskRepo.findByPlan(PLAN_ID)).isEmpty();
        }

        @Test
        @DisplayName("删叶子只删自己，兄弟不受影响")
        void deleteLeafOnly() {
            TaskCommandService.TaskCreated a = service.create(cmd(null, "A"), OPERATOR);
            service.create(cmd(null, "B"), OPERATOR);

            assertThat(service.delete(a.taskPk())).isEqualTo(1);
            assertThat(taskRepo.findByPlan(PLAN_ID)).hasSize(1);
        }

        @Test
        @DisplayName("删子树同时清掉两端在子树内的依赖边，后继不再被孤儿边卡住（S-100）")
        void deleteCleansDependenciesOfSubtree() {
            TaskCommandService.TaskCreated pred = service.create(cmd(null, "前置"), OPERATOR);
            TaskCommandService.TaskCreated mid = service.create(cmd(pred.taskPk(), "中间"), OPERATOR);
            TaskCommandService.TaskCreated succ = service.create(cmd(null, "后继"), OPERATOR);
            depRepo.save(Dependency.create(PLAN_ID, pred.taskPk(), succ.taskPk(), DepType.FS, 0));
            depRepo.save(Dependency.create(PLAN_ID, mid.taskPk(), succ.taskPk(), DepType.FS, 2));

            assertThat(service.delete(pred.taskPk())).isEqualTo(2);

            assertThat(depRepo.findByPlan(PLAN_ID)).as("两端都被删的边一条不剩").isEmpty();
            // 删掉前置之后后继可以人工指定时间（不再被已看不见的前置拒 E30230）
            service.update(succ.taskPk(), new UpdateTaskCommand(0, null, null, null, null,
                null, null, T0, T0.plusSeconds(3600), false, null, null), OPERATOR);
            assertThat(taskRepo.findById(succ.taskPk()).orElseThrow().timeSource())
                .isEqualTo(TimeSource.MANUAL);
        }

        @Test
        @DisplayName("删子树也清掉只一端在子树的边（孤儿子边）")
        void deleteKeepsDependenciesWithLiveEnd() {
            TaskCommandService.TaskCreated pred = service.create(cmd(null, "前置"), OPERATOR);
            TaskCommandService.TaskCreated other = service.create(cmd(null, "外人"), OPERATOR);
            depRepo.save(Dependency.create(PLAN_ID, pred.taskPk(), other.taskPk(), DepType.FS, 0));
            depRepo.save(Dependency.create(PLAN_ID, other.taskPk(), pred.taskPk(), DepType.FS, 0));

            assertThat(service.delete(pred.taskPk())).isEqualTo(1);

            assertThat(depRepo.findByPlan(PLAN_ID)).as("出边与入边都要清，不能在册任务留下悬空前置")
                .isEmpty();
        }

        @Test
        @DisplayName("删不存在的任务 → E30222")
        void deleteMissing() {
            assertThatThrownBy(() -> service.delete(12345L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30222);
        }
    }

    @Nested
    @DisplayName("A-02 新建 · 字段装配与门禁顺序")
    class CreateAttributes {

        @Test
        @DisplayName("新建时阶段/系统/责任人/执行人/工期/时间/约束一项不落地落库")
        void createCarriesAllAttributes() {
            CreateTaskCommand full = new CreateTaskCommand(PLAN_ID, null, "全字段", 11L, 22L,
                45, DurationUnit.MINUTE, 33L, List.of(101L, 102L), false, null,
                T0, T0.plusSeconds(2700), ConstraintType.SNET, T0);

            TaskCommandService.TaskCreated created = service.create(full, OPERATOR);
            Task saved = taskRepo.findById(created.taskPk()).orElseThrow();

            assertThat(saved.stageId()).isEqualTo(11L);
            assertThat(saved.systemId()).isEqualTo(22L);
            assertThat(saved.ownerId()).isEqualTo(33L);
            assertThat(saved.executorIds()).containsExactly(101L, 102L);
            assertThat(saved.duration().minutes()).isEqualTo(45);
            assertThat(saved.durationUnit()).isEqualTo(DurationUnit.MINUTE);
            assertThat(saved.planTime().start()).isEqualTo(T0);
            assertThat(saved.planTime().finish()).isEqualTo(T0.plusSeconds(2700));
            assertThat(saved.constraintType()).isEqualTo(ConstraintType.SNET);
            assertThat(saved.constraintDate()).isEqualTo(T0);
        }

        @Test
        @DisplayName("工期单位不传按分钟：写成 null 或让 Duration 拿 null 单位都会把工期算错一个量级")
        void durationUnitDefaultsToMinute() {
            CreateTaskCommand cmd = new CreateTaskCommand(PLAN_ID, null, "默认单位", null, null,
                30, null, null, null, false, null, null, null, null, null);

            TaskCommandService.TaskCreated created = service.create(cmd, OPERATOR);
            Task saved = taskRepo.findById(created.taskPk()).orElseThrow();

            assertThat(saved.duration().minutes()).isEqualTo(30);
            assertThat(saved.durationUnit()).isEqualTo(DurationUnit.MINUTE);
        }

        @Test
        @DisplayName("里程碑带 0 工期合法，且标记为里程碑")
        void milestoneWithZeroDuration() {
            CreateTaskCommand cmd = new CreateTaskCommand(PLAN_ID, null, "里程碑", null, null,
                0, null, null, null, true, null, null, null, null, null);

            TaskCommandService.TaskCreated created = service.create(cmd, OPERATOR);
            Task saved = taskRepo.findById(created.taskPk()).orElseThrow();

            assertThat(saved.isMilestone()).isTrue();
            assertThat(saved.duration().minutes()).isZero();
        }

        @Test
        @DisplayName("名称超长 → E10001")
        void nameTooLong() {
            assertThatThrownBy(() -> service.create(cmd(null, "任".repeat(201)), OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E10001);
        }

        @Test
        @DisplayName("非 ASAP 约束缺约束时间 → E10001（漏拦会被当成 ASAP 静默排错时间）")
        void constraintNeedsDate() {
            CreateTaskCommand bad = new CreateTaskCommand(PLAN_ID, null, "约束", null, null,
                null, null, null, null, false, null, null, null, ConstraintType.MSO, null);

            assertThatThrownBy(() -> service.create(bad, OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E10001);
        }

        @Test
        @DisplayName("ASAP 约束却带了约束时间 → E10001")
        void asapRejectsConstraintDate() {
            CreateTaskCommand bad = new CreateTaskCommand(PLAN_ID, null, "约束", null, null,
                null, null, null, null, false, null, null, null, ConstraintType.ASAP, T0);

            assertThatThrownBy(() -> service.create(bad, OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E10001);
        }

        @Test
        @DisplayName("计划不存在 → E20002")
        void planMissing() {
            CreateTaskCommand bad = new CreateTaskCommand(424242L, null, "无主", null, null,
                null, null, null, null, false, null, null, null, null, null);

            assertThatThrownBy(() -> service.create(bad, OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E20002);
        }

        @Test
        @DisplayName("手工编号把序列推到该号，下一个自动号不会撞上它")
        void manualTaskIdPushesSequencePastIt() {
            CreateTaskCommand manual = new CreateTaskCommand(PLAN_ID, null, "手工号", null, null,
                null, null, null, null, false, "000042", null, null, null, null);

            TaskCommandService.TaskCreated created = service.create(manual, OPERATOR);

            // 手工号原样落库，且序列被推到 42（中间的 1..41 记为作废空洞）
            assertThat(created.taskId()).isEqualTo("000042");
            assertThat(seq).isEqualTo(42L);
            // 真正要钉的是“不撞号”：下一个自动号必须是 43
            assertThat(service.create(cmd(null, "自动号"), OPERATOR).taskId())
                .isEqualTo("000043");
        }

        @Test
        @DisplayName("层级封顶在 8 层：第 9 层 E30202，且在取号之前拦下（不烧编号）")
        void depthLimitReachedBeforeIdAllocation() {
            Long parent = null;
            for (int level = 1; level <= 8; level++) {
                parent = service.create(cmd(parent, "L" + level), OPERATOR).taskPk();
            }
            Long deepest = parent;
            long seqBefore = seq;

            assertThatThrownBy(() -> service.create(cmd(deepest, "L9"), OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30202);

            assertThat(seq).isEqualTo(seqBefore);
        }
    }

    @Nested
    @DisplayName("A-03 更新 · 字段装配")
    class UpdateAttributes {

        @Test
        @DisplayName("责任人/阶段/所属系统/时间锁一次性装配到位")
        void updateAppliesOwnerStageSystemAndLock() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);

            service.update(created.taskPk(), new UpdateTaskCommand(0, null, null, null, 33L,
                11L, 22L, null, null, false, true, null), OPERATOR);

            Task saved = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(saved.ownerId()).isEqualTo(33L);
            assertThat(saved.stageId()).isEqualTo(11L);
            assertThat(saved.systemId()).isEqualTo(22L);
            assertThat(saved.isTimeLocked()).isTrue();
        }

        @Test
        @DisplayName("更新时工期单位不传也按分钟")
        void updateDurationUnitDefaultsToMinute() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);

            service.update(created.taskPk(), new UpdateTaskCommand(0, null, 75, null, null,
                null, null, null, null, false, null, null), OPERATOR);

            Task saved = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(saved.duration().minutes()).isEqualTo(75);
            assertThat(saved.durationUnit()).isEqualTo(DurationUnit.MINUTE);
        }

        @Test
        @DisplayName("任务主键为 null → E30222，不能漏成 NPE")
        void updateNullPk() {
            assertThatThrownBy(() -> service.update(null,
                new UpdateTaskCommand(0, "新名", null, null, null, null, null, null, null,
                    false, null, null), OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30222);
        }
    }

    @Nested
    @DisplayName("A-04 删除 · 脏数据与主键门禁")
    class DeleteGuards {

        @Test
        @DisplayName("主键为 null → E30222")
        void deleteNullPk() {
            assertThatThrownBy(() -> service.delete(null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30222);
        }

        @Test
        @DisplayName("历史脏数据缺 wbs_code → E30207 点名原因，不去按空前缀删整层")
        void deleteTaskWithoutWbs() {
            Task dirty = Task.restore(new TaskSnapshot(777L, TaskId.of("000777"), PLAN_ID,
                null, null, 1, false, "脏数据", null, null, null, null, null, null, false,
                false, ConstraintType.ASAP, null, TimeSource.SCHEDULED, null, null, null, 0, null, List.of(), 0, null, null, null, null, true));
            taskRepo.save(dirty);

            assertThatThrownBy(() -> service.delete(777L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30207);
        }
    }

    @Nested
    @DisplayName("A-05 审计 · 约束/锁定的「谁定的」（S-08e）")
    class AuditWhoSetIt {

        @Test
        @DisplayName("新建带人工约束：只写 constraint 键，目标就是新任务，操作人原样落下")
        void createWithConstraintAuditsConstraintKeyOnly() {
            CreateTaskCommand full = new CreateTaskCommand(PLAN_ID, null, "带约束", null, null,
                45, DurationUnit.MINUTE, null, null, false, null,
                T0, T0.plusSeconds(2700), ConstraintType.SNET, T0);

            TaskCommandService.TaskCreated created = service.create(full, OPERATOR);

            assertThat(audits).hasSize(1);
            com.bank.cutplan.shared.audit.AuditEntry e = audits.get(0);
            assertThat(e.planId()).isEqualTo(PLAN_ID);
            assertThat(e.action()).isEqualTo(com.bank.cutplan.shared.audit.AuditAction.TASK_CHANGE);
            assertThat(e.targetType()).isEqualTo("TASK");
            assertThat(e.targetId()).isEqualTo(String.valueOf(created.taskPk()));
            assertThat(e.operatorId()).isEqualTo(OPERATOR);
            assertThat(e.result()).isEqualTo(com.bank.cutplan.shared.audit.AuditEntry.RESULT_SUCCESS);
            // 键分离：新建带约束时不得顺手把 timeLocked 也记上（那会让锁定人指向错的人）
            assertThat(e.afterData()).containsOnlyKeys("constraint");
        }

        @Test
        @DisplayName("无操作人或 0 号操作人：不写审计，不能编个 0 号出来")
        void noOperatorMeansNoAudit() {
            CreateTaskCommand full = new CreateTaskCommand(PLAN_ID, null, "带约束", null, null,
                45, DurationUnit.MINUTE, null, null, false, null,
                T0, T0.plusSeconds(2700), ConstraintType.SNET, T0);
            CreateTaskCommand full2 = new CreateTaskCommand(PLAN_ID, null, "带约束2", null, null,
                45, DurationUnit.MINUTE, null, null, false, null,
                T0, T0.plusSeconds(2700), ConstraintType.SNET, T0);

            TaskCommandService.TaskCreated ok = service.create(full, null);
            service.create(full2, 0L);

            assertThat(taskRepo.findById(ok.taskPk()).orElseThrow().constraintType())
                .isEqualTo(ConstraintType.SNET);
            assertThat(audits).isEmpty();
        }

        @Test
        @DisplayName("改时间锁：只写 timeLocked 键；不带时间锁的更新一条也不写")
        void updateLockAuditsLockKeyOnly() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);

            service.update(created.taskPk(), new UpdateTaskCommand(0, "只改名", null, null,
                null, null, null, null, null, false, null, null), OPERATOR);
            assertThat(audits).as("没碰锁定不该产生「锁定人」").isEmpty();

            service.update(created.taskPk(), new UpdateTaskCommand(0, null, null, null,
                null, null, null, null, null, false, true, null), OPERATOR);

            assertThat(audits).hasSize(1);
            com.bank.cutplan.shared.audit.AuditEntry e = audits.get(0);
            assertThat(e.targetType()).isEqualTo("TASK");
            assertThat(e.targetId()).isEqualTo(String.valueOf(created.taskPk()));
            assertThat(e.operatorId()).isEqualTo(OPERATOR);
            assertThat(e.afterData()).containsOnlyKeys("timeLocked");
        }

        @Test
        @DisplayName("设截止日期：只写 deadline 键，不动约束/计划时间/锁定")
        void updateDeadlineAuditsDeadlineKeyOnly() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            Task before = taskRepo.findById(created.taskPk()).orElseThrow();

            service.update(created.taskPk(), new UpdateTaskCommand(0, null, null, null,
                null, null, null, null, null, false, null, T0.plusSeconds(7200)), OPERATOR);

            Task after = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(after.deadline()).isEqualTo(T0.plusSeconds(7200));
            assertThat(after.constraintType()).as("截止不是约束，不许顺手改约束类型")
                .isEqualTo(before.constraintType());
            assertThat(after.constraintDate()).isNull();
            assertThat(after.planTime()).isEqualTo(before.planTime());
            assertThat(after.isTimeLocked()).isFalse();
            assertThat(audits).hasSize(1);
            assertThat(audits.get(0).afterData()).containsOnlyKeys("deadline");
        }

        @Test
        @DisplayName("不带截止日期的更新：截止保持原值，且不产生 deadline 审计键")
        void updateWithoutDeadlineKeepsIt() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            service.update(created.taskPk(), new UpdateTaskCommand(0, null, null, null,
                null, null, null, null, null, false, null, T0.plusSeconds(7200)), OPERATOR);
            audits.clear();

            service.update(created.taskPk(), new UpdateTaskCommand(0, "改名", null, null,
                null, null, null, null, null, false, null, null), OPERATOR);

            assertThat(taskRepo.findById(created.taskPk()).orElseThrow().deadline())
                .isEqualTo(T0.plusSeconds(7200));
            assertThat(audits).as("null 表示本次不改，不能当成清空").isEmpty();
        }

        @Test
        @DisplayName("清空截止日期（L-89）：专门入口只写 deadline=cleared 审计，字段真变 null")
        void clearDeadlineWritesClearedAuditKeyOnly() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            TaskCommandService.TaskUpdated set = service.update(created.taskPk(),
                new UpdateTaskCommand(0, null, null, null,
                    null, null, null, null, null, false, null, T0.plusSeconds(7200)), OPERATOR);
            audits.clear();
            Task before = taskRepo.findById(created.taskPk()).orElseThrow();

            TaskCommandService.TaskUpdated cleared =
                service.clearDeadline(created.taskPk(), set.version(), OPERATOR);

            Task after = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(after.deadline()).as("清空后截止日期真为 null").isNull();
            assertThat(after.constraintDate()).as("清空不是约束变更").isNull();
            assertThat(after.constraintType()).isEqualTo(before.constraintType());
            assertThat(after.planTime()).isEqualTo(before.planTime());
            assertThat(after.isTimeLocked()).isFalse();
            assertThat(cleared.version()).isEqualTo(after.version());
            assertThat(audits).hasSize(1);
            assertThat(audits.get(0).afterData())
                .containsOnlyKeys("deadline").containsEntry("deadline", "cleared");
        }

        @Test
        @DisplayName("清空截止日期：版本过期报 E30220，不静默按新值覆盖")
        void clearDeadlineRejectsStaleVersion() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            service.update(created.taskPk(), new UpdateTaskCommand(0, null, null, null,
                null, null, null, null, null, false, null, T0.plusSeconds(7200)), OPERATOR);
            audits.clear();

            assertThatThrownBy(() -> service.clearDeadline(created.taskPk(), 0 - 1, OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30220);
            assertThat(taskRepo.findById(created.taskPk()).orElseThrow().deadline())
                .as("被拒后截止日期不能被清").isEqualTo(T0.plusSeconds(7200));
            assertThat(audits).isEmpty();
        }

        @Test
        @DisplayName("清空截止日期：本来就是空时幂等、零审计、版本不变")
        void clearDeadlineWhenAlreadyNullIsNoop() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            Task before = taskRepo.findById(created.taskPk()).orElseThrow();

            TaskCommandService.TaskUpdated again =
                service.clearDeadline(created.taskPk(), before.version(), OPERATOR);

            Task after = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(after.deadline()).isNull();
            assertThat(again.version()).isEqualTo(before.version());
            assertThat(audits).as("没东西可清就不该编一条 cleared 审计").isEmpty();
        }
    }

    @Nested
    @DisplayName("实际时间入口 · 自动打点 + 修正进审计（S-15b）")
    class ActualTime {

        private java.time.Clock originalClock;

        @org.junit.jupiter.api.BeforeEach
        void installClock() {
            originalClock = com.bank.cutplan.shared.ClockSupport.clock();
            com.bank.cutplan.shared.ClockSupport.install(
                java.time.Clock.fixed(T0, java.time.ZoneOffset.UTC));
        }

        @org.junit.jupiter.api.AfterEach
        void restoreClock() {
            com.bank.cutplan.shared.ClockSupport.install(originalClock);
        }

        private ActualTimeCommand command(int version, ActualTimeCommand.Kind kind,
                                          Instant start, Instant finish, String reason) {
            return new ActualTimeCommand(version, kind, start, finish, reason);
        }

        @Test
        @DisplayName("点开始：服务端时钟打点 + 推进行中 1% + 审计只写 actualStart")
        void startRecordsActualAndAdvancesStatus() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            audits.clear();

            service.applyActual(created.taskPk(),
                command(created.version(), ActualTimeCommand.Kind.START, null, null, null),
                OPERATOR);

            Task after = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(after.actualStart()).isEqualTo(T0);
            assertThat(after.actualFinish()).isNull();
            assertThat(after.status().name()).isEqualTo("IN_PROGRESS");
            assertThat(after.progress()).isEqualTo(1);
            assertThat(audits).hasSize(1);
            assertThat(audits.get(0).afterData())
                .containsOnlyKeys("actualStart").containsEntry("actualStart", T0.toString());
        }

        @Test
        @DisplayName("点完成：打实际完成 + 状态 DONE/100% + 审计只写 actualFinish")
        void finishRecordsActualAndMarksDone() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            service.applyActual(created.taskPk(),
                command(created.version(), ActualTimeCommand.Kind.START, null, null, null),
                OPERATOR);
            Task started = taskRepo.findById(created.taskPk()).orElseThrow();
            audits.clear();

            service.applyActual(created.taskPk(),
                command(started.version(), ActualTimeCommand.Kind.FINISH, null, null, null),
                OPERATOR);

            Task after = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(after.actualFinish()).isEqualTo(T0);
            assertThat(after.status().name()).isEqualTo("DONE");
            assertThat(after.progress()).isEqualTo(100);
            assertThat(audits).hasSize(1);
            assertThat(audits.get(0).afterData())
                .containsOnlyKeys("actualFinish").containsEntry("actualFinish", T0.toString());
        }

        @Test
        @DisplayName("已完成任务改期：打了实际完成也照样要二次确认（E30208）")
        void finishedTaskStillRequiresConfirmWhenRescheduling() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            service.applyActual(created.taskPk(),
                command(created.version(), ActualTimeCommand.Kind.FINISH, null, null, null),
                OPERATOR);
            Task done = taskRepo.findById(created.taskPk()).orElseThrow();

            UpdateTaskCommand move = new UpdateTaskCommand(done.version(), null, null, null,
                null, null, null, T0.plusSeconds(60), T0.plusSeconds(3600), false, null, null);
            assertThatThrownBy(() -> service.update(created.taskPk(), move, OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30208);

            TaskCommandService.TaskUpdated ok = service.update(created.taskPk(),
                new UpdateTaskCommand(done.version(), null, null, null, null, null, null,
                    T0.plusSeconds(60), T0.plusSeconds(3600), true, null, null), OPERATOR);
            assertThat(ok.taskPk()).isEqualTo(created.taskPk());
            Task moved = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(moved.planTime()).as("二次确认后计划时间真改了")
                .isEqualTo(TimeRange.of(T0.plusSeconds(60), T0.plusSeconds(3600)));
            assertThat(moved.actualFinish())
                .as("改期不能抹掉已打的实际完成").isEqualTo(T0);
        }

        @Test
        @DisplayName("已完成再打点：E30229，零副作用零审计")
        void doneTaskCannotBeMarkedAgain() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            service.applyActual(created.taskPk(),
                command(created.version(), ActualTimeCommand.Kind.FINISH, null, null, null),
                OPERATOR);
            Task done = taskRepo.findById(created.taskPk()).orElseThrow();
            audits.clear();

            assertThatThrownBy(() -> service.applyActual(created.taskPk(),
                command(done.version(), ActualTimeCommand.Kind.START, null, null, null),
                OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30229);

            Task after = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(after.version()).isEqualTo(done.version());
            assertThat(after.actualStart()).isNull();
            assertThat(audits).isEmpty();
        }

        @Test
        @DisplayName("修正：写 actualStart/actualFinish/reason 三键，不动状态与进度，null 记空串")
        void correctWritesThreeKeysAndKeepsStatus() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            service.applyActual(created.taskPk(),
                command(created.version(), ActualTimeCommand.Kind.START, null, null, null),
                OPERATOR);
            Task started = taskRepo.findById(created.taskPk()).orElseThrow();
            audits.clear();

            service.applyActual(created.taskPk(),
                command(started.version(), ActualTimeCommand.Kind.CORRECT,
                    T0.plusSeconds(600), null, "补录实际开始"), OPERATOR);

            Task after = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(after.actualStart()).isEqualTo(T0.plusSeconds(600));
            assertThat(after.actualFinish()).isNull();
            assertThat(after.status().name()).as("修时间不是任务又动了").isEqualTo("IN_PROGRESS");
            assertThat(after.progress()).isEqualTo(1);
            assertThat(audits).hasSize(1);
            assertThat(audits.get(0).afterData()).containsOnlyKeys(
                "actualStart", "actualFinish", "reason")
                .containsEntry("actualStart", T0.plusSeconds(600).toString())
                .containsEntry("actualFinish", "")
                .containsEntry("reason", "补录实际开始");
        }

        @Test
        @DisplayName("修正不填原因：E30227，零审计")
        void correctWithoutReasonRejected() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            audits.clear();

            assertThatThrownBy(() -> service.applyActual(created.taskPk(),
                command(created.version(), ActualTimeCommand.Kind.CORRECT,
                    T0, null, "  "), OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30227);
            assertThat(audits).isEmpty();
        }

        @Test
        @DisplayName("版本过期：E30220，先拦写入再谈打点，零审计")
        void staleVersionRejected() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            audits.clear();

            assertThatThrownBy(() -> service.applyActual(created.taskPk(),
                command(created.version() - 1, ActualTimeCommand.Kind.START, null, null, null),
                OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30220);
            assertThat(taskRepo.findById(created.taskPk()).orElseThrow().actualStart()).isNull();
            assertThat(audits).isEmpty();
        }
    }

    @Nested
    @DisplayName("停用与激活（S-16c）")
    class ActiveToggle {

        @Test
        @DisplayName("停用：只翻标志位，时间/工期/约束不变，审计只写 active=false")
        void deactivateKeepsScheduleAndWritesAudit() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            Task before = taskRepo.findById(created.taskPk()).orElseThrow();
            audits.clear();

            TaskCommandService.TaskActiveResult off = service.setActive(created.taskPk(),
                created.version(), false, OPERATOR);

            Task after = taskRepo.findById(created.taskPk()).orElseThrow();
            assertThat(after.active()).isFalse();
            assertThat(off.active()).isFalse();
            assertThat(off.rescheduleRequired()).as("停用不触发重算").isFalse();
            assertThat(after.planTime()).isEqualTo(before.planTime());
            assertThat(after.duration()).isEqualTo(before.duration());
            assertThat(after.constraintType()).isEqualTo(before.constraintType());
            assertThat(audits).hasSize(1);
            assertThat(audits.get(0).afterData())
                .containsOnlyKeys("active").containsEntry("active", "false");
        }

        @Test
        @DisplayName("重复停用：幂等空操作，零审计、版本不变")
        void deactivateTwiceIsNoop() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            service.setActive(created.taskPk(), created.version(), false, OPERATOR);
            audits.clear();
            Task before = taskRepo.findById(created.taskPk()).orElseThrow();

            TaskCommandService.TaskActiveResult again =
                service.setActive(created.taskPk(), before.version(), false, OPERATOR);

            assertThat(again.version()).isEqualTo(before.version());
            assertThat(again.rescheduleRequired()).isFalse();
            assertThat(audits).as("没翻标志就不该编一条审计").isEmpty();
        }

        @Test
        @DisplayName("激活：真翻回活动时 rescheduleRequired=true，审计 active=true")
        void activateRequiresReschedule() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            service.setActive(created.taskPk(), created.version(), false, OPERATOR);
            audits.clear();
            Task before = taskRepo.findById(created.taskPk()).orElseThrow();

            TaskCommandService.TaskActiveResult on =
                service.setActive(created.taskPk(), before.version(), true, OPERATOR);

            assertThat(taskRepo.findById(created.taskPk()).orElseThrow().active()).isTrue();
            assertThat(on.active()).isTrue();
            assertThat(on.rescheduleRequired()).as("激活必须让前端跑重算").isTrue();
            assertThat(audits).hasSize(1);
            assertThat(audits.get(0).afterData()).containsEntry("active", "true");
        }

        @Test
        @DisplayName("本来就活动时再激活：幂等空操作，不要求重算、零审计")
        void activateWhenAlreadyActiveIsNoop() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            audits.clear();

            TaskCommandService.TaskActiveResult on =
                service.setActive(created.taskPk(), created.version(), true, OPERATOR);

            assertThat(on.active()).isTrue();
            assertThat(on.rescheduleRequired()).isFalse();
            assertThat(audits).isEmpty();
        }

        @Test
        @DisplayName("汇总任务停用：走领域 E30204，标志位不动")
        void deactivateSummaryRejected() {
            TaskCommandService.TaskCreated parent = service.create(cmd(null, "摘要"), OPERATOR);
            service.create(cmd(parent.taskPk(), "子任务"), OPERATOR);
            audits.clear();

            assertThatThrownBy(() -> service.setActive(parent.taskPk(), parent.version(), false,
                OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30204);
            assertThat(taskRepo.findById(parent.taskPk()).orElseThrow().active()).isTrue();
            assertThat(audits).isEmpty();
        }

        @Test
        @DisplayName("版本过期：E30220，标志位不动、零审计")
        void staleVersionRejected() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);
            audits.clear();

            assertThatThrownBy(() -> service.setActive(created.taskPk(),
                created.version() + 1, false, OPERATOR))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30220);
            assertThat(taskRepo.findById(created.taskPk()).orElseThrow().active()).isTrue();
            assertThat(audits).isEmpty();
        }
    }

    // ------------------------------------------------------------------

    private CreateTaskCommand cmd(Long parentPk, String name) {
        return new CreateTaskCommand(PLAN_ID, parentPk, name, null, null, null, null,
            null, new ArrayList<>(), false, null, null, null, null, null);
    }

    private static Plan plan(Long id, PlanStatus status) {
        Plan p = Plan.create("P" + id, "计划" + id, "B001",
            TimeRange.of(T0, T0.plusSeconds(86_400)), 1L);
        p.restoreIdentity(id, status, 0L);
        return p;
    }

    /** 只读计划仓储的测试替身。 */
    private static final class FakePlanRepository implements PlanRepository {
        private final java.util.Map<Long, Plan> store = new java.util.HashMap<>();

        FakePlanRepository(Plan plan) {
            put(plan);
        }

        void put(Plan plan) {
            store.put(plan.id(), plan);
        }

        @Override
        public Optional<Plan> findById(Long planPk) {
            return Optional.ofNullable(store.get(planPk));
        }

        /** 结构代次自增：内存替身只记账，断言用 bumpCount 或 planVersion 观察。 */
        int bumpCount;

        @Override
        public int bumpVersion(Long planPk, long operatorId) {
            Plan plan = store.get(planPk);
            if (plan == null) {
                return 0;
            }
            plan.bumpVersion();
            bumpCount++;
            return 1;
        }
    }
}
