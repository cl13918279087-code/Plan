package com.bank.cutplan.application.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.repository.InMemoryEditLockStore;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import com.bank.cutplan.task.domain.repository.TaskIdSequenceRepository;
import com.bank.cutplan.task.domain.repository.TaskIdVoidRepository;
import com.bank.cutplan.task.domain.service.TaskIdGenerator;
import com.bank.cutplan.task.domain.service.WbsOrchestrator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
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

    private static final Long PLAN_ID = 100L;
    private static final Long OPERATOR = 9001L;
    private static final Instant T0 = Instant.parse("2026-12-20T00:00:00Z");

    private InMemoryTaskRepository taskRepo;
    private FakePlanRepository planRepo;
    private InMemoryEditLockStore lockStore;
    private TaskCommandService service;
    private long seq;

    @BeforeEach
    void setUp() {
        taskRepo = new InMemoryTaskRepository();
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
            new EditLockService(lockStore, taskRepo));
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
                DurationUnit.MINUTE, null, null, null, null, null, false, null));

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
                    false, null)))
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
                DurationUnit.MINUTE, null, null, null, T0, T0.plusSeconds(7200), false, null));

            assertThat(taskRepo.findById(created.taskPk()).orElseThrow()
                .duration().minutes()).isEqualTo(120);
        }

        @Test
        @DisplayName("只改结束时间 → E30225")
        void halfTimeRangeRejected() {
            TaskCommandService.TaskCreated created = service.create(cmd(null, "任务"), OPERATOR);

            assertThatThrownBy(() -> service.update(created.taskPk(),
                new UpdateTaskCommand(0, null, null, null, null, null, null, null,
                    T0.plusSeconds(60), false, null)))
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
                    false, null), OPERATOR))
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
                    false, null), OPERATOR))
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
                null, null, null, null, false, null), OPERATOR);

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
        @DisplayName("删不存在的任务 → E30222")
        void deleteMissing() {
            assertThatThrownBy(() -> service.delete(12345L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30222);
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
    }
}
