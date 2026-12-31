package com.bank.cutplan.application.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.TimeSource;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TaskSnapshot;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryEditLockStore;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import com.bank.cutplan.task.domain.service.HierarchyValidator;
import com.bank.cutplan.task.domain.service.WbsOrchestrator;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * 任务结构服务单测（T-S1-10：A-05 移动 / A-06 批量排序）。
 *
 * <p>这里验证的是「移动之后整棵树的编号长什么样」——这是最容易出错、
 * 也最容易被跳过的一点：只改被移动节点自身的 code 而不级联子树，
 * 表面测试能过，导出的计划表却是错的。
 */
class TaskStructureServiceTest {

    private static final Long PLAN_ID = 100L;
    private static final Long OTHER_PLAN = 200L;
    private static final Instant T0 = Instant.parse("2026-12-20T00:00:00Z");

    private InMemoryTaskRepository taskRepo;
    private FakePlanRepository planRepo;
    private InMemoryEditLockStore lockStore;
    private TaskStructureService service;
    private long idSeq;

    @BeforeEach
    void setUp() {
        taskRepo = new InMemoryTaskRepository();
        planRepo = new FakePlanRepository();
        planRepo.put(plan(PLAN_ID, PlanStatus.DRAFT));
        planRepo.put(plan(OTHER_PLAN, PlanStatus.DRAFT));
        idSeq = 0;
        WbsOrchestrator orchestrator = new WbsOrchestrator(taskRepo);
        lockStore = new InMemoryEditLockStore();
        service = new TaskStructureService(taskRepo, planRepo,
            new HierarchyValidator(taskRepo), orchestrator,
            new EditLockService(lockStore, taskRepo));
    }

    @Nested
    @DisplayName("A-05 移动")
    class Move {

        @Test
        @DisplayName("跨父移动：自身与整棵子树编号一起换，旧父下自动紧凑")
        void moveAcrossParentsRewritesSubtree() {
            Long a = seed(PLAN_ID, "A", null, "1", 1);
            Long b = seed(PLAN_ID, "B", null, "2", 2);
            Long b1 = seed(PLAN_ID, "B1", b, "2.1", 1);
            Long b1x = seed(PLAN_ID, "B1x", b1, "2.1.1", 1);
            Long c = seed(PLAN_ID, "C", null, "3", 3);

            // 把 B1（带一个孩子）从 B 挪到 A 的第 1 位
            service.move(b1, new MoveTaskCommand(a, 1, 0));

            assertThat(wbsOf(a)).isEqualTo("1");
            assertThat(wbsOf(b1)).isEqualTo("1.1");
            // 关键断言：子树跟着换前缀，不是仍停在 2.1.1
            assertThat(wbsOf(b1x)).isEqualTo("1.1.1");
            // 旧父 B 失去了唯一的孩子，但同级位置不变
            assertThat(wbsOf(b)).isEqualTo("2");
            assertThat(wbsOf(c)).isEqualTo("3");
        }

        @Test
        @DisplayName("前缀改号按点号分界：移走 1 不动同号段兄弟 12 / 12.1（不带点号会把它们一并改成深一级）")
        void moveDoesNotTouchSiblingWithSameNumericPrefix() {
            Long a = seed(PLAN_ID, "A", null, "1", 1);
            Long j = seed(PLAN_ID, "J", null, "12", 2);
            Long j1 = seed(PLAN_ID, "J1", j, "12.1", 1);
            // 一条 1~7 层的竖链作新父（目标层号 8，允许的最深层）
            Long c = seed(PLAN_ID, "C1", null, "3", 3);
            for (int depth = 2; depth <= 7; depth++) {
                c = seed(PLAN_ID, "C" + depth, c,
                    "3" + ".1".repeat(depth - 1), 1);
            }
            Long chainLeaf = c;

            // 把 A 挂到 7 层父下：旧前缀 "1" 不得命中 "12" / "12.1"
            // （不带点号时 "12.1" 会被拼成 10 层，直接抛 E30202 而整个移动失败）
            service.move(a, new MoveTaskCommand(chainLeaf, 1, 0));

            assertThat(taskRepo.findById(a).orElseThrow().wbsCode().level()).isEqualTo(8);
            // 兄弟 12 所属子树层级只能是两层（1 层根 + 1 层子），被多拼一级即为前缀越界
            assertThat(taskRepo.findById(j).orElseThrow().wbsCode().level()).isEqualTo(1);
            assertThat(taskRepo.findById(j1).orElseThrow().wbsCode().level()).isEqualTo(2);
            assertThat(wbsOf(j1)).isEqualTo(wbsOf(j) + ".1");
        }

        @Test
        @DisplayName("移走后旧父腾出的位置由后者补上，编号不留空洞")
        void moveCompactsOldParent() {
            Long a = seed(PLAN_ID, "A", null, "1", 1);
            Long b = seed(PLAN_ID, "B", null, "2", 2);
            Long c = seed(PLAN_ID, "C", null, "3", 3);
            Long a1 = seed(PLAN_ID, "A1", a, "1.1", 1);

            // C 移到 A 下第 1 位；顶级只剩 A、B，必须重排成 1、2
            service.move(c, new MoveTaskCommand(a, 1, 0));

            assertThat(wbsOf(a)).isEqualTo("1");
            assertThat(wbsOf(b)).isEqualTo("2");     // 原 2，删了 C 仍是 2
            assertThat(wbsOf(c)).isEqualTo("1.1");
            assertThat(wbsOf(a1)).isEqualTo("1.2");  // 原 1.1 被挤到第 2 位
        }

        @Test
        @DisplayName("同父调序：两个孩子互换位置，编号随之互换")
        void moveWithinSameParent() {
            Long a = seed(PLAN_ID, "A", null, "1", 1);
            Long a1 = seed(PLAN_ID, "A1", a, "1.1", 1);
            Long a2 = seed(PLAN_ID, "A2", a, "1.2", 2);

            service.move(a2, new MoveTaskCommand(a, 1, 0));

            assertThat(wbsOf(a1)).isEqualTo("1.2");
            assertThat(wbsOf(a2)).isEqualTo("1.1");
        }

        @Test
        @DisplayName("升为顶级：移到自己原父的父层")
        void moveToRoot() {
            Long a = seed(PLAN_ID, "A", null, "1", 1);
            Long a1 = seed(PLAN_ID, "A1", a, "1.1", 1);
            Long a2 = seed(PLAN_ID, "A2", a, "1.2", 2);

            service.move(a2, new MoveTaskCommand(null, 2, 0));

            assertThat(wbsOf(a)).isEqualTo("1");
            assertThat(wbsOf(a1)).isEqualTo("1.1");
            assertThat(wbsOf(a2)).isEqualTo("2");
        }

        @Test
        @DisplayName("跨计划移动被拒（E30201）")
        void rejectCrossPlan() {
            Long other = seed(OTHER_PLAN, "X", null, "1", 1);
            Long mine = seed(PLAN_ID, "A", null, "1", 1);

            assertThatThrownBy(() -> service.move(mine, new MoveTaskCommand(other, 1, 0)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30201);
        }

        @Test
        @DisplayName("移到自己子孙下被拒（成环，E30203）")
        void rejectCycle() {
            Long a = seed(PLAN_ID, "A", null, "1", 1);
            Long a1 = seed(PLAN_ID, "A1", a, "1.1", 1);

            assertThatThrownBy(() -> service.move(a, new MoveTaskCommand(a1, 1, 0)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30203);
        }

        @Test
        @DisplayName("版本不匹配被拒（E30220），且不动任何数据")
        void rejectStaleVersion() {
            Long a = seed(PLAN_ID, "A", null, "1", 1);
            Long b = seed(PLAN_ID, "B", null, "2", 2);

            assertThatThrownBy(() -> service.move(b, new MoveTaskCommand(a, 1, 99)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30220);
            assertThat(wbsOf(b)).isEqualTo("2");
        }

        @Test
        @DisplayName("目标位置越界被拒（E30211）")
        void rejectBadSortNo() {
            Long a = seed(PLAN_ID, "A", null, "1", 1);
            Long b = seed(PLAN_ID, "B", null, "2", 2);

            assertThatThrownBy(() -> service.move(b, new MoveTaskCommand(a, 5, 0)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30211);
        }

        @Test
        @DisplayName("带操作人：别人持锁时拒绝移动（E30221），位置与编号都不动")
        void rejectWhenLockedByOther() {
            Long a = seed(PLAN_ID, "A", null, "1", 1);
            Long b = seed(PLAN_ID, "B", null, "2", 2);
            lockStore.tryAcquire(b, "8888", "别人", Duration.ofMinutes(1));

            // 关键：operatorId 必须真的传到锁检查里（传 null 就等于放行）
            assertThatThrownBy(() -> service.move(b, new MoveTaskCommand(a, 1, 0), 9001L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30221);
            assertThat(wbsOf(b)).isEqualTo("2");
            assertThat(wbsOf(a)).isEqualTo("1");
        }

        @Test
        @DisplayName("带操作人：自己持锁时必须能保存（锁不拦本人）")
        void allowWhenLockedBySelf() {
            Long a = seed(PLAN_ID, "A", null, "1", 1);
            Long b = seed(PLAN_ID, "B", null, "2", 2);
            lockStore.tryAcquire(b, "9001", "本人", Duration.ofMinutes(1));

            service.move(b, new MoveTaskCommand(a, 1, 0), 9001L);

            assertThat(wbsOf(b)).isEqualTo("1.1");
        }

        @Test
        @DisplayName("不带操作人：按既有语义不做锁检查（旧调用路径）")
        void noOperatorSkipsLockCheck() {
            Long a = seed(PLAN_ID, "A", null, "1", 1);
            Long b = seed(PLAN_ID, "B", null, "2", 2);
            lockStore.tryAcquire(b, "8888", "别人", Duration.ofMinutes(1));

            service.move(b, new MoveTaskCommand(a, 1, 0));

            assertThat(wbsOf(b)).isEqualTo("1.1");
        }

        @Test
        @DisplayName("脏数据缺 wbs_code 被拒（E30207），不拿 null 去重写子树")
        void rejectDirtyTaskWithoutWbs() {
            taskRepo.save(Task.restore(new TaskSnapshot(777L, TaskId.of("000777"), PLAN_ID,
                null, null, 1, false, "脏数据", null, null, null, null, null, null, false,
                false, ConstraintType.ASAP, null, TimeSource.SCHEDULED, null, null, null, 0, null, List.of(), 0, null, null, null, null, true)));

            assertThatThrownBy(() -> service.move(777L, new MoveTaskCommand(null, 1, 0)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30207);
        }

        @Test
        @DisplayName("任务主键为 null / 任务不存在都被拒（E30222），不是 NPE")
        void rejectMissingTask() {
            assertThatThrownBy(() -> service.move(null, new MoveTaskCommand(null, 1, 0)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30222);
            assertThatThrownBy(() -> service.move(999_999L, new MoveTaskCommand(null, 1, 0)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30222);
        }

        @Test
        @DisplayName("已发布计划禁止结构变更（E30212）")
        void rejectApprovedPlan() {
            planRepo.put(plan(PLAN_ID, PlanStatus.APPROVED));
            Long a = seed(PLAN_ID, "A", null, "1", 1);
            Long b = seed(PLAN_ID, "B", null, "2", 2);

            assertThatThrownBy(() -> service.move(b, new MoveTaskCommand(a, 1, 0)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30212);
        }
    }

    @Nested
    @DisplayName("A-06 批量排序")
    class Reorder {

        @Test
        @DisplayName("整层倒序：编号按新顺序重写")
        void reorderReversesLayer() {
            Long a1 = seed(PLAN_ID, "A1", null, "1", 1);
            Long a2 = seed(PLAN_ID, "A2", null, "2", 2);
            Long a3 = seed(PLAN_ID, "A3", null, "3", 3);

            service.reorder(PLAN_ID, null, Arrays.asList(a3, a2, a1));

            assertThat(wbsOf(a3)).isEqualTo("1");
            assertThat(wbsOf(a2)).isEqualTo("2");
            assertThat(wbsOf(a1)).isEqualTo("3");
        }

        @Test
        @DisplayName("重排父层后子层编号跟着换")
        void reorderCascadesToChildren() {
            Long a = seed(PLAN_ID, "A", null, "1", 1);
            Long b = seed(PLAN_ID, "B", null, "2", 2);
            Long b1 = seed(PLAN_ID, "B1", b, "2.1", 1);
            Long b1x = seed(PLAN_ID, "B1x", b1, "2.1.1", 1);

            service.reorder(PLAN_ID, null, Arrays.asList(b, a));

            assertThat(wbsOf(b)).isEqualTo("1");
            assertThat(wbsOf(b1)).isEqualTo("1.1");
            assertThat(wbsOf(b1x)).isEqualTo("1.1.1");
            assertThat(wbsOf(a)).isEqualTo("2");
        }

        @Test
        @DisplayName("漏传节点被拒（E10001），不允许把没列出的挤到末尾")
        void rejectPartialList() {
            Long a1 = seed(PLAN_ID, "A1", null, "1", 1);
            Long a2 = seed(PLAN_ID, "A2", null, "2", 2);

            assertThatThrownBy(() -> service.reorder(PLAN_ID, null, List.of(a2)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E10001);
            assertThat(wbsOf(a1)).isEqualTo("1");
        }

        @Test
        @DisplayName("重复主键被拒（E10001）")
        void rejectDuplicates() {
            Long a1 = seed(PLAN_ID, "A1", null, "1", 1);
            seed(PLAN_ID, "A2", null, "2", 2);

            assertThatThrownBy(() -> service.reorder(PLAN_ID, null, Arrays.asList(a1, a1)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E10001);
        }

        @Test
        @DisplayName("指定父层重排：只动该层，父层与其它层编号不变")
        void reorderUnderExplicitParent() {
            Long a = seed(PLAN_ID, "A", null, "1", 1);
            Long a1 = seed(PLAN_ID, "A1", a, "1.1", 1);
            Long a2 = seed(PLAN_ID, "A2", a, "1.2", 2);
            Long b = seed(PLAN_ID, "B", null, "2", 2);

            service.reorder(PLAN_ID, a, Arrays.asList(a2, a1));

            assertThat(wbsOf(a2)).isEqualTo("1.1");
            assertThat(wbsOf(a1)).isEqualTo("1.2");
            assertThat(wbsOf(a)).isEqualTo("1");
            assertThat(wbsOf(b)).isEqualTo("2");
        }

        @Test
        @DisplayName("父节点属于别的计划被拒（E30201），不借父链改另一张图")
        void rejectParentFromOtherPlan() {
            Long other = seed(OTHER_PLAN, "X", null, "1", 1);
            Long mine = seed(PLAN_ID, "A", null, "1", 1);

            assertThatThrownBy(() -> service.reorder(PLAN_ID, other, List.of(mine)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30201);
            assertThat(wbsOf(mine)).isEqualTo("1");
            assertThat(wbsOf(other)).isEqualTo("1");
        }

        @Test
        @DisplayName("计划不存在被拒（E20002）")
        void rejectMissingPlan() {
            Long a1 = seed(PLAN_ID, "A1", null, "1", 1);

            assertThatThrownBy(() -> service.reorder(999L, null, List.of(a1)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E20002);
        }

        @Test
        @DisplayName("顺序未变时受影响数为 0")
        void noopWhenOrderUnchanged() {
            Long a1 = seed(PLAN_ID, "A1", null, "1", 1);
            Long a2 = seed(PLAN_ID, "A2", null, "2", 2);

            TaskStructureService.ReorderResult r =
                service.reorder(PLAN_ID, null, Arrays.asList(a1, a2));

            assertThat(r.affectedTaskCount()).isZero();
        }
    }

    // ------------------------------------------------------------------

    /** 直接落库一条任务，跳过应用层（本类测的是"位置怎么变"，不是"怎么建"）。 */
    private Long seed(Long planId, String name, Long parentPk, String wbs, int sortNo) {
        Task t = Task.create(planId, TaskId.ofSequence(++idSeq), name, parentPk,
            WbsCode.of(wbs), sortNo);
        taskRepo.save(t);
        return t.id();
    }

    private String wbsOf(Long pk) {
        return taskRepo.findById(pk).orElseThrow().wbsCode().value();
    }

    private static Plan plan(Long id, PlanStatus status) {
        Plan p = Plan.create("P" + id, "计划" + id, "B001",
            TimeRange.of(T0, T0.plusSeconds(86_400)), 1L);
        p.restoreIdentity(id, status, 0L);
        return p;
    }

    /** 只读计划仓储的测试替身。 */
    private static final class FakePlanRepository implements PlanRepository {
        private final Map<Long, Plan> store = new HashMap<>();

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