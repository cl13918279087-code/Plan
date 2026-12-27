package com.bank.cutplan.application.task;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.service.CycleDetector;
import com.bank.cutplan.schedule.domain.service.DependencyGraph;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditAction;
import com.bank.cutplan.shared.audit.AuditEntry;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeSource;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.transaction.annotation.Transactional;

/**
 * 依赖命令服务（T-S3-07 配套：建依赖）。
 *
 * <p>为什么成环检测放在应用层而不是 {@code Dependency.create}：
 * 判环需要全图，聚合根只有自己一条边。把全图塞进构造函数等于让每个依赖都拖着整张图，
 * 所以环检测由 {@link CycleDetector} 承担，这里负责「取图 → 判环 → 落库」的顺序。
 *
 * <p>校验顺序不可调换（先廉价后昂贵，设计 §7.3）：
 * 计划可编辑 → 两端任务存在且同计划 → 自环 → 重复 → 成环 → 落库。
 * 「重复」排在「成环」之前：重复是用户最容易犯的错（拖两次），
 * 先报「已经有了」比先算一遍全图更直接。
 */
public class DependencyCommandService {

    /** lag 的合理边界：±365 天。超出就是明显的手滑或少写了单位。 */
    static final int MAX_LAG_MINUTES = 365 * 24 * 60;

    /** 审计目标类型。 */
    private static final String TARGET_DEPENDENCY = "DEPENDENCY";

    private final TaskRepository taskRepo;
    private final DependencyRepository depRepo;
    private final PlanRepository planRepo;
    private final AuditLogRepository auditLog;

    public DependencyCommandService(TaskRepository taskRepo, DependencyRepository depRepo,
                                    PlanRepository planRepo, AuditLogRepository auditLog) {
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
        this.depRepo = Objects.requireNonNull(depRepo, "depRepo");
        this.planRepo = Objects.requireNonNull(planRepo, "planRepo");
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
    }

    /**
     * 新增一条 FS 依赖：{@code predecessorPk} 完成后 {@code successorPk} 才能开始。
     *
     * @param successorPk 后继任务主键（来自路径）
     * @param cmd         前置任务与 lag
     * @param operatorId  操作人
     * @return 落库后的依赖标识
     */
    @Transactional
    public DependencyAdded add(Long successorPk, AddDependencyCommand cmd, long operatorId) {
        Objects.requireNonNull(cmd, "cmd");
        Long predecessorPk = cmd.predecessorPk();
        if (successorPk == null || predecessorPk == null) {
            throw new BusinessException(ErrorCode.E10001, "依赖两端任务主键不能为空");
        }
        if (cmd.lagMinutes() < -MAX_LAG_MINUTES || cmd.lagMinutes() > MAX_LAG_MINUTES) {
            throw new BusinessException(ErrorCode.E10001,
                "滞后时间超出范围（±" + MAX_LAG_MINUTES + " 分钟）");
        }

        // 1) 两端必须存在且同计划：跨计划建依赖会让两张图的闭包互相污染
        Task successor = loadTask(successorPk);
        Task predecessor = loadTask(predecessorPk);
        if (!Objects.equals(successor.planId(), predecessor.planId())) {
            throw new BusinessException(ErrorCode.E30304);
        }
        Long planId = successor.planId();
        Plan plan = planRepo.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        plan.ensureStructuralChangeAllowed();

        // 2) 自环：Dependency.create 内也会拦，这里先拦一次是为了不白构造对象
        if (Objects.equals(predecessorPk, successorPk)) {
            throw new BusinessException(ErrorCode.E30301);
        }

        // 3) 重复：先给友好提示；最终裁判仍是唯一约束（并发下先查后插必然漏）
        if (depRepo.exists(planId, predecessorPk, successorPk)) {
            throw new BusinessException(ErrorCode.E30303);
        }

        // 4) 成环：只有在现有图上判过才敢插
        Dependency dep = Dependency.create(planId, predecessorPk, successorPk,
            DepType.FS, cmd.lagMinutes());
        assertAcyclic(planId, predecessorPk, successorPk);

        depRepo.save(dep);
        boolean sourceNormalized = normalizeSuccessorSource(successor);
        bumpPlanVersion(plan, operatorId);
        writeAudit(planId, predecessorPk, successorPk, cmd.lagMinutes(), operatorId,
            sourceNormalized);

        return new DependencyAdded(planId, predecessorPk, successorPk, cmd.lagMinutes());
    }

    /**
     * 删除一条依赖（{@code predecessorPk} → {@code successorPk}）。
     *
     * <p>删除做成幂等：不存在时返回 0 而不是报错。
     * 双击、重试、两个窗口同时删都会碰到「已经没了」，对用户而言那就是成功。
     *
     * @return 实际删除条数
     */
    @Transactional
    public int remove(Long successorPk, Long predecessorPk, long operatorId) {
        if (successorPk == null || predecessorPk == null) {
            throw new BusinessException(ErrorCode.E10001, "依赖两端任务主键不能为空");
        }
        Task successor = loadTask(successorPk);
        Long planId = successor.planId();
        Plan plan = planRepo.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        plan.ensureStructuralChangeAllowed();

        int removed = depRepo.delete(planId, predecessorPk, successorPk);
        if (removed > 0) {
            // 只有真删掉了才推进代次：幂等重试（删已经没了的那条）不该让整张图的缓存失效
            bumpPlanVersion(plan, operatorId);
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("predecessorPk", predecessorPk);
            before.put("successorPk", successorPk);
            auditLog.write(new AuditEntry(planId, AuditAction.TASK_CHANGE, TARGET_DEPENDENCY,
                predecessorPk + "->" + successorPk, before, Map.of(), operatorId,
                AuditEntry.RESULT_SUCCESS));
        }
        return removed;
    }

    // ------------------------------------------------------------------

    /** 取全图 + 环检测；成环时把路径拼进 E30302 的提示。 */
    private void assertAcyclic(Long planId, Long predecessorPk, Long successorPk) {
        List<Task> tasks = taskRepo.findByPlan(planId);
        List<Long> pks = new ArrayList<>(tasks.size());
        Map<Long, String> labels = new LinkedHashMap<>();
        for (Task task : tasks) {
            pks.add(task.id());
            labels.put(task.id(), task.taskId() == null ? String.valueOf(task.id())
                : task.taskId().value());
        }
        DependencyGraph graph = DependencyGraph.build(pks, depRepo.findByPlan(planId));
        new CycleDetector(graph, pk -> labels.getOrDefault(pk, String.valueOf(pk)))
            .ensureAcyclic(predecessorPk, successorPk);
    }

    /**
     * 给「人工指定时间」的后继加前置后，来源标记不能再是 MANUAL（决策 ②：有前置必为推算）。
     *
     * <p>不清 MSO 约束的后果不是报错而是重算 E30413 冲突：约束钉着人工那一刻，
     * 按前置推算的结果必然与它不同，用户看到的是「加了个前置反而冲突了」。
     * 时间值本身不在这里改（由重算按前置推算覆盖），本方法只管来源与约束；
     * {@code timeLocked} 不动：锁定是「重算跳过」的独立语义，与来源无关。
     *
     * @return 是否发生了归一（审计据此留痕）
     */
    private boolean normalizeSuccessorSource(Task successor) {
        if (successor.timeSource() != TimeSource.MANUAL) {
            return false;
        }
        if (successor.constraintType() == ConstraintType.MSO) {
            successor.changeConstraint(ConstraintType.ASAP, null);
        }
        successor.markScheduledTime();
        taskRepo.save(successor);
        return true;
    }

    private Task loadTask(Long taskPk) {
        if (taskPk == null) {
            throw new BusinessException(ErrorCode.E30222);
        }
        return taskRepo.findById(taskPk)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30222));
    }

    /**
     * 依赖图变了，推结构代次（L-80）。
     *
     * <p>不做的后果不是「排程报错」而是「排程算错」：拓扑序缓存以 {@code plan_version}
     * 为唯一命中判据，版本不变就继续复用旧顺序，后继任务会排到前置任务完成之前，
     * 写库成功、不报错、不告警。
     *
     * <p>影响行数为 0 说明计划在本事务里已被删除（并发归档）：报 E20002，
     * 不能当作成功继续写审计——那会留下一条「改了已经不存在的东西」的记录。
     */
    private void bumpPlanVersion(Plan plan, long operatorId) {
        int rows = planRepo.bumpVersion(plan.id(), operatorId);
        if (rows == 0) {
            throw new BusinessException(ErrorCode.E20002);
        }
        // 不在本地再 bump 一次：真值在库里，本地加会与仓储自增错位（内存替身会双计）
    }

    /** 审计与业务同事务：业务回滚了审计也该回滚，否则日志里留下一次没发生的操作。 */
    private void writeAudit(Long planId, Long predecessorPk, Long successorPk,
                            int lagMinutes, long operatorId, boolean sourceNormalized) {
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("predecessorPk", predecessorPk);
        after.put("successorPk", successorPk);
        after.put("depType", DepType.FS);
        after.put("lagMinutes", lagMinutes);
        if (sourceNormalized) {
            after.put("successorTimeSource", "scheduled");
        }
        auditLog.write(new AuditEntry(planId, AuditAction.TASK_CHANGE, TARGET_DEPENDENCY,
            predecessorPk + "->" + successorPk, Map.of(), after, operatorId,
            AuditEntry.RESULT_SUCCESS));
    }

    /** 建依赖的结果。 */
    public record DependencyAdded(Long planId, Long predecessorPk, Long successorPk,
                                  int lagMinutes) {
    }
}