package com.bank.cutplan.application.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditEntry;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.TimeSource;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TaskSnapshot;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 依赖命令服务单测（T-S3-07 配套）。
 *
 * <p>重点在**校验顺序与门禁**：自环、跨计划、重复、成环各自必须在落库前拦下，
 * 且失败时不能留下半条依赖。SQL 由仓储 IT 对真库验证，这里不碰数据库。
 */
class DependencyCommandServiceTest {

    private static final Long PLAN_ID = 100L;
    private static final Long OTHER_PLAN = 200L;
    private static final Long MISSING_PLAN = 300L;
    private static final Long OPERATOR = 9001L;
    private static final Instant T0 = Instant.parse("2026-12-20T00:00:00Z");

    private InMemoryTaskRepository taskRepo;
    private FakeDependencyRepository depRepo;
    private RecordingAuditLog auditLog;
    private DependencyCommandService service;
    private CountingPlanRepo planRepo;
    private Plan plan;
    private long nextPk = 1000;
    private int saves;

    @BeforeEach
    void setUp() {
        saves = 0;
        taskRepo = new InMemoryTaskRepository() {
            @Override
            public Long save(Task task) {
                saves++;
                return super.save(task);
            }
        };
        depRepo = new FakeDependencyRepository();
        auditLog = new RecordingAuditLog();
        Map<Long, Plan> plans = new HashMap<>();
        plan = plan(PLAN_ID, PlanStatus.DRAFT);
        plans.put(PLAN_ID, plan);
        plans.put(OTHER_PLAN, plan(OTHER_PLAN, PlanStatus.DRAFT));
        planRepo = new CountingPlanRepo(plans);
        service = new DependencyCommandService(taskRepo, depRepo, planRepo, auditLog);
    }

    @Test
    @DisplayName("建依赖：A → B 落库成功，审计写入一条 SUCCESS")
    void addPersistsAndAudits() {
        Long a = newTask(PLAN_ID);
        Long b = newTask(PLAN_ID);

        DependencyCommandService.DependencyAdded added =
            service.add(b, new AddDependencyCommand(a, 30), OPERATOR);

        assertThat(added.predecessorPk()).isEqualTo(a);
        assertThat(added.successorPk()).isEqualTo(b);
        assertThat(added.lagMinutes()).isEqualTo(30);
        assertThat(depRepo.findByPlan(PLAN_ID)).hasSize(1);
        assertThat(auditLog.entries).hasSize(1);
        assertThat(auditLog.entries.get(0).result()).isEqualTo(AuditEntry.RESULT_SUCCESS);
        assertThat(auditLog.entries.get(0).afterData())
            .containsEntry("predecessorPk", a)
            .containsEntry("successorPk", b);
    }

    @Test
    @DisplayName("L-80：建依赖必须推进结构代次 —— 版本不变拓扑序缓存永不失效，重算会按旧顺序排")
    void addBumpsPlanVersion() {
        Long a = newTask(PLAN_ID);
        Long b = newTask(PLAN_ID);

        service.add(b, new AddDependencyCommand(a, 0), OPERATOR);

        assertThat(planRepo.bumpCount).isEqualTo(1);
        assertThat(plan.planVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("L-80：删掉依赖推进代次；删一条本来就不存在的（幂等重试）不推进")
    void removeBumpsOnlyWhenActuallyDeleted() {
        Long a = newTask(PLAN_ID);
        Long b = newTask(PLAN_ID);
        service.add(b, new AddDependencyCommand(a, 0), OPERATOR);
        int afterAdd = planRepo.bumpCount;

        service.remove(b, a, OPERATOR);
        assertThat(planRepo.bumpCount).isEqualTo(afterAdd + 1);

        // 再删一次：已经没了，属于幂等成功，但整张图的缓存不该因此失效
        assertThat(service.remove(b, a, OPERATOR)).isZero();
        assertThat(planRepo.bumpCount).isEqualTo(afterAdd + 1);
    }

    @Test
    @DisplayName("L-80：代次推进落库失败（计划被并发删除）报 E20002，且不写成功审计")
    void bumpFailureIsNotSilent() {
        Long a = newTask(PLAN_ID);
        Long b = newTask(PLAN_ID);
        planRepo.failBump = true;

        assertThatThrownBy(() -> service.add(b, new AddDependencyCommand(a, 0), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E20002);
        assertThat(auditLog.entries).isEmpty();
    }

    @Test
    @DisplayName("建依赖：自环被拒（E30301），且一条都没落库")
    void rejectsSelfLoop() {
        Long a = newTask(PLAN_ID);

        assertThatThrownBy(() -> service.add(a, new AddDependencyCommand(a, 0), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30301);

        assertThat(depRepo.findByPlan(PLAN_ID)).isEmpty();
        assertThat(auditLog.entries).isEmpty();
    }

    @Test
    @DisplayName("建依赖：跨计划被拒（E30201），不写入任何一边")
    void rejectsCrossPlan() {
        Long a = newTask(OTHER_PLAN);
        Long b = newTask(PLAN_ID);

        assertThatThrownBy(() -> service.add(b, new AddDependencyCommand(a, 0), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30304);

        assertThat(depRepo.findByPlan(PLAN_ID)).isEmpty();
        assertThat(depRepo.findByPlan(OTHER_PLAN)).isEmpty();
    }

    @Test
    @DisplayName("建依赖：重复依赖被拒（E30303），库里仍只有一条")
    void rejectsDuplicate() {
        Long a = newTask(PLAN_ID);
        Long b = newTask(PLAN_ID);
        service.add(b, new AddDependencyCommand(a, 0), OPERATOR);

        assertThatThrownBy(() -> service.add(b, new AddDependencyCommand(a, 0), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30303);

        assertThat(depRepo.findByPlan(PLAN_ID)).hasSize(1);
    }

    @Test
    @DisplayName("建依赖：成环被拒（E30302），提示里带完整环路径")
    void rejectsCycleWithPath() {
        Long a = newTask(PLAN_ID);
        Long b = newTask(PLAN_ID);
        Long c = newTask(PLAN_ID);
        service.add(b, new AddDependencyCommand(a, 0), OPERATOR);
        service.add(c, new AddDependencyCommand(b, 0), OPERATOR);

        // c → a 会闭合 a → b → c → a
        assertThatThrownBy(() -> service.add(a, new AddDependencyCommand(c, 0), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                BusinessException be = (BusinessException) e;
                assertThat(be.code()).isEqualTo(ErrorCode.E30302);
                // 提示必须是“带路径”的：只说会成环，用户只能靠猜去删边
                assertThat(be.renderMessage()).contains("→");
            });

        assertThat(depRepo.findByPlan(PLAN_ID)).hasSize(2);
    }

    @Test
    @DisplayName("建依赖：lag 超出 ±365 天被拒（明显的手滑，不当成合法输入）")
    void rejectsOutOfRangeLag() {
        Long a = newTask(PLAN_ID);
        Long b = newTask(PLAN_ID);
        int tooBig = DependencyCommandService.MAX_LAG_MINUTES + 1;

        assertThatThrownBy(() -> service.add(b, new AddDependencyCommand(a, tooBig), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10001);

        assertThat(depRepo.findByPlan(PLAN_ID)).isEmpty();
    }

    @Test
    @DisplayName("建依赖：前置任务不存在被拒（E30222）")
    void rejectsMissingPredecessor() {
        Long b = newTask(PLAN_ID);

        assertThatThrownBy(() -> service.add(b, new AddDependencyCommand(999_999L, 0), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30222);
    }

    @Test
    @DisplayName("删依赖：已存在的边被删掉并写审计")
    void removeDeletesAndAudits() {
        Long a = newTask(PLAN_ID);
        Long b = newTask(PLAN_ID);
        service.add(b, new AddDependencyCommand(a, 0), OPERATOR);

        int removed = service.remove(b, a, OPERATOR);

        assertThat(removed).isEqualTo(1);
        assertThat(depRepo.findByPlan(PLAN_ID)).isEmpty();
        assertThat(auditLog.entries).hasSize(2);
    }

    @Test
    @DisplayName("删依赖：不存在的边视为已删（幂等，不报错）")
    void removeIsIdempotent() {
        Long a = newTask(PLAN_ID);
        Long b = newTask(PLAN_ID);

        assertThat(service.remove(b, a, OPERATOR)).isZero();
        // 没删掉东西就不该留审计：日志里不能出现没发生过的操作
        assertThat(auditLog.entries).isEmpty();
    }

    @Test
    @DisplayName("删依赖：完成后可以重建反向边（不加闭环就行）")
    void removeUnblocksRebuilding() {
        Long a = newTask(PLAN_ID);
        Long b = newTask(PLAN_ID);
        service.add(b, new AddDependencyCommand(a, 0), OPERATOR);
        service.remove(b, a, OPERATOR);

        assertThat(service.add(b, new AddDependencyCommand(a, 30), OPERATOR).lagMinutes())
            .isEqualTo(30);
        assertThat(depRepo.findByPlan(PLAN_ID)).hasSize(1);
    }

    @Test
    @DisplayName("建依赖：两端主键为空被拒（E10001），一条都不落库")
    void rejectsNullEndpoints() {
        Long a = newTask(PLAN_ID);

        assertThatThrownBy(() -> service.add(null, new AddDependencyCommand(a, 0), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10001);
        assertThatThrownBy(() -> service.add(a, new AddDependencyCommand(null, 0), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10001);
        assertThat(depRepo.findByPlan(PLAN_ID)).isEmpty();
    }

    @Test
    @DisplayName("建依赖：负向 lag 越界同样被拒（下界不能漏）")
    void rejectsNegativeOutOfRangeLag() {
        Long a = newTask(PLAN_ID);
        Long b = newTask(PLAN_ID);
        int tooSmall = -DependencyCommandService.MAX_LAG_MINUTES - 1;

        assertThatThrownBy(() -> service.add(b, new AddDependencyCommand(a, tooSmall), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10001);
        assertThat(depRepo.findByPlan(PLAN_ID)).isEmpty();
    }

    @Test
    @DisplayName("建依赖：两端任务所属计划已被删除 → E20002，不凭空建图")
    void rejectsMissingPlan() {
        Long a = newTask(MISSING_PLAN);
        Long b = newTask(MISSING_PLAN);
        DependencyCommandService orphanService = new DependencyCommandService(
            taskRepo, depRepo, new CountingPlanRepo(new HashMap<>()), auditLog);

        assertThatThrownBy(() -> orphanService.add(b, new AddDependencyCommand(a, 0), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E20002);
        assertThat(depRepo.findByPlan(MISSING_PLAN)).isEmpty();
        assertThat(auditLog.entries).isEmpty();
    }

    @Test
    @DisplayName("删依赖：两端主键为空被拒（E10001）")
    void removeRejectsNullEndpoints() {
        assertThatThrownBy(() -> service.remove(null, 1L, OPERATOR))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10001);
        assertThatThrownBy(() -> service.remove(1L, null, OPERATOR))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10001);
    }

    @Test
    @DisplayName("删依赖：任务所属计划已不存在 → E20002")
    void removeRejectsMissingPlan() {
        Long a = newTask(MISSING_PLAN);
        DependencyCommandService orphanService = new DependencyCommandService(
            taskRepo, depRepo, new CountingPlanRepo(new HashMap<>()), auditLog);

        assertThatThrownBy(() -> orphanService.remove(a, a, OPERATOR))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E20002);
    }

    @Test
    @DisplayName("成环提示：任务缺业务编号时用主键兑底，不能 NPE 也不能写 null")
    void cyclePathToleratesMissingTaskId() {
        Long a = newTask(PLAN_ID);
        taskRepo.save(Task.restore(new TaskSnapshot(8888L, null, PLAN_ID, null,
            WbsCode.root(88), 88, false, "无编号脏数据", null, null, null, null, null,
            null, false, false, ConstraintType.ASAP, null, TimeSource.SCHEDULED, null, null, null, 0, null, List.of(), 0, null, null, null, null, true)));
        service.add(8888L, new AddDependencyCommand(a, 0), OPERATOR);

        assertThatThrownBy(() -> service.add(a, new AddDependencyCommand(8888L, 0), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                BusinessException be = (BusinessException) e;
                assertThat(be.code()).isEqualTo(ErrorCode.E30302);
                // 编号缺失的节点在路径里显示主键，不出现 "null"
                assertThat(be.renderMessage()).contains("8888").doesNotContain("null");
            });
    }

    // ------------------------------------------------------------------

    @Test
    @DisplayName("S-13e2：给 MANUAL 后继加前置 —— 来源退回 SCHEDULED、MSO 约束清成 ASAP 并落库")
    void addPredecessorNormalizesManualSuccessor() {
        Long a = newTask(PLAN_ID);
        Long b = manualTask(PLAN_ID);
        int baseline = saves;

        service.add(b, new AddDependencyCommand(a, 0), OPERATOR);

        Task after = taskRepo.findById(b).orElseThrow();
        assertThat(after.timeSource()).isEqualTo(TimeSource.SCHEDULED);
        assertThat(after.timeSourceBy()).isNull();
        assertThat(after.timeSourceAt()).isNull();
        assertThat(after.constraintType()).isEqualTo(ConstraintType.ASAP);
        assertThat(after.constraintDate()).isNull();
        // 内存替身存的是同一个对象引用，不 save 也「看起来」改了 —— 用写入次数钉住真的落了库
        assertThat(saves - baseline).isEqualTo(1);
        assertThat(auditLog.entries.get(0).afterData())
            .containsEntry("successorTimeSource", "scheduled");
    }

    @Test
    @DisplayName("S-13e2：本就是推算的后继不动 —— 不白写一行，审计不多嘴")
    void addPredecessorLeavesScheduledSuccessorUntouched() {
        Long a = newTask(PLAN_ID);
        Long b = newTask(PLAN_ID);
        Task before = taskRepo.findById(b).orElseThrow();
        before.changeConstraint(ConstraintType.SNET, T0);
        int baseline = saves;

        service.add(b, new AddDependencyCommand(a, 0), OPERATOR);

        Task after = taskRepo.findById(b).orElseThrow();
        assertThat(after.timeSource()).isEqualTo(TimeSource.SCHEDULED);
        assertThat(after.constraintType()).isEqualTo(ConstraintType.SNET);
        assertThat(after.constraintDate()).isEqualTo(T0);
        assertThat(saves - baseline).isZero();
        assertThat(auditLog.entries.get(0).afterData())
            .doesNotContainKey("successorTimeSource");
    }

    @Test
    @DisplayName("S-13e2：MANUAL 但约束不是 MSO（脏数据）—— 只归一来源，不碰别的约束")
    void addPredecessorKeepsNonMsoConstraint() {
        Long a = newTask(PLAN_ID);
        Long b = newTask(PLAN_ID);
        Task dirty = taskRepo.findById(b).orElseThrow();
        dirty.changeConstraint(ConstraintType.SNET, T0);
        dirty.markManualTime(OPERATOR);

        service.add(b, new AddDependencyCommand(a, 0), OPERATOR);

        Task after = taskRepo.findById(b).orElseThrow();
        assertThat(after.timeSource()).isEqualTo(TimeSource.SCHEDULED);
        assertThat(after.constraintType()).isEqualTo(ConstraintType.SNET);
        assertThat(after.constraintDate()).isEqualTo(T0);
    }

    // ------------------------------------------------------------------

    /** 造一个「人工指定时间」的后继：MSO 约束钉在 T0 + 来源 MANUAL + 留痕操作人。 */
    private Long manualTask(Long planId) {
        Long pk = newTask(planId);
        Task task = taskRepo.findById(pk).orElseThrow();
        task.changeConstraint(ConstraintType.MSO, T0);
        task.markManualTime(OPERATOR);
        return pk;
    }

    private Long newTask(Long planId) {
        Task task = Task.create(planId, TaskId.of(String.format("%06d", nextPk)), "任务" + nextPk,
            null, WbsCode.root((int) nextPk - 999), 1);
        task.changeTime(TimeRange.of(T0, T0.plusSeconds(3600)), ChangeCause.MANUAL, true);
        taskRepo.save(task);
        return task.id();
    }

    private static Plan plan(Long id, PlanStatus status) {
        Plan p = Plan.create("P" + id, "计划" + id, "B001",
            TimeRange.of(T0, T0.plusSeconds(86_400)), 1L);
        p.restoreIdentity(id, status, 0L);
        return p;
    }

    /** 依赖仓储的内存替身：只做「存 + 查」，不模拟唯一约束（那是真库的事）。 */
    private static final class FakeDependencyRepository implements DependencyRepository {
        private final List<Dependency> rows = new ArrayList<>();
        private long seq = 0;

        @Override
        public List<Dependency> findByPlan(Long planId) {
            return rows.stream().filter(d -> Objects.equals(d.planId(), planId)).toList();
        }

        @Override
        public List<Dependency> findBySuccessor(Long planId, Long taskPk) {
            return rows.stream()
                .filter(d -> Objects.equals(d.planId(), planId) && d.pointsTo(taskPk)).toList();
        }

        @Override
        public List<Dependency> findByPredecessor(Long planId, Long taskPk) {
            return rows.stream()
                .filter(d -> Objects.equals(d.planId(), planId) && d.comesFrom(taskPk)).toList();
        }

        @Override
        public void save(Dependency dep) {
            rows.add(Dependency.restore(++seq, dep.planId(), dep.predecessorId(),
                dep.successorId(), dep.depType(), dep.lagMinutes()));
        }

        @Override
        public boolean exists(Long planId, Long predecessorId, Long successorId) {
            return rows.stream().anyMatch(d -> Objects.equals(d.planId(), planId)
                && Objects.equals(d.predecessorId(), predecessorId)
                && Objects.equals(d.successorId(), successorId));
        }

        @Override
        public int delete(Long planId, Long predecessorId, Long successorId) {
            int before = rows.size();
            rows.removeIf(d -> Objects.equals(d.planId(), planId)
                && Objects.equals(d.predecessorId(), predecessorId)
                && Objects.equals(d.successorId(), successorId));
            return before - rows.size();
        }

        @Override
        public int deleteByTaskIds(Long planId, Collection<Long> taskPks) {
            int before = rows.size();
            rows.removeIf(d -> Objects.equals(d.planId(), planId)
                && (taskPks.contains(d.predecessorId()) || taskPks.contains(d.successorId())));
            return before - rows.size();
        }
    }

    /**
     * 计划仓储替身：必须实现结构代次自增。
     *
     * <p>用 lambda 简短，但端口新增 `bumpVersion` 后 lambda 会掉进默认实现而抛异常——
     * 这条路径恰恰是要断言的（依赖变更多久推进一次代次），所以写成显式类并计数。
     */
    private static final class CountingPlanRepo implements PlanRepository {

        private final Map<Long, Plan> plans;
        private int bumpCount;
        private boolean failBump;

        CountingPlanRepo(Map<Long, Plan> plans) {
            this.plans = plans;
        }

        @Override
        public Optional<Plan> findById(Long planPk) {
            return Optional.ofNullable(plans.get(planPk));
        }

        @Override
        public int bumpVersion(Long planPk, long operatorId) {
            if (failBump) {
                return 0;
            }
            Plan plan = plans.get(planPk);
            if (plan == null) {
                return 0;
            }
            plan.bumpVersion();
            bumpCount++;
            return 1;
        }
    }

    /** 只记录不清洗的审计替身。 */
    private static final class RecordingAuditLog implements AuditLogRepository {
        private final List<AuditEntry> entries = new ArrayList<>();

        @Override
        public void write(AuditEntry entry) {
            entries.add(entry);
        }

        @Override
        public java.util.Optional<Long> latestOperator(Long planId, String targetType,
                                                       String targetId, String field) {
            return java.util.Optional.empty();
        }
    }
}