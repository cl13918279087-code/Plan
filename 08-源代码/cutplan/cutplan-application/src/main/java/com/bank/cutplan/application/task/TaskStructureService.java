package com.bank.cutplan.application.task;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import com.bank.cutplan.task.domain.service.HierarchyValidator;
import com.bank.cutplan.task.domain.service.WbsOrchestrator;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.transaction.annotation.Transactional;

/**
 * 任务结构服务：A-05 移动/升降级、A-06 批量排序（T-S1-10）。
 *
 * <p>与 {@link TaskCommandService} 的区别：那边改的是任务**属性**（名称/时间/工期），
 * 这边改的是任务**位置**。位置变更不发时间事件、不触发排程重算——
 * 拖一下位置就把整张甘特重算一遍，是明确否掉的方案。
 *
 * <p>移动的落地顺序（不可调换）：
 * 加载任务 → 计划可编辑 → 版本校验 → 七道闸门 → 挂到目标父末尾 →
 * 重写旧子树前缀 → 目标父下按目标位置重排 → 旧父下紧凑化。
 *
 * <p>为什么先"挂到末尾"再重排：直接按目标位置写 {@code sort_no} 会与占位兄弟并列，
 * 排序结果取决于数据库的隐式平局顺序，等于把正确性交给运气。
 */
public class TaskStructureService {

    private final TaskRepository taskRepo;
    private final PlanRepository planRepo;
    private final HierarchyValidator validator;
    private final WbsOrchestrator orchestrator;
    private final EditLockService lockService;

    public TaskStructureService(TaskRepository taskRepo, PlanRepository planRepo,
                                HierarchyValidator validator, WbsOrchestrator orchestrator,
                                EditLockService lockService) {
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
        this.planRepo = Objects.requireNonNull(planRepo, "planRepo");
        this.validator = Objects.requireNonNull(validator, "validator");
        this.orchestrator = Objects.requireNonNull(orchestrator, "orchestrator");
        this.lockService = Objects.requireNonNull(lockService, "lockService");
    }

    /** A-05：把任务移到新父节点下的指定位置（同父即同层排序）；不感知操作人时不做锁检查。 */
    @Transactional
    public TaskMoved move(Long taskPk, MoveTaskCommand cmd) {
        return move(taskPk, cmd, null);
    }

    /** A-05：把任务移到新父节点下的指定位置（同父即同层排序）。 */
    @Transactional
    public TaskMoved move(Long taskPk, MoveTaskCommand cmd, Long operatorId) {
        Objects.requireNonNull(cmd, "cmd");
        Task task = loadTask(taskPk);
        Plan plan = loadEditablePlan(task.planId());
        lockService.assertNotLockedByOther(taskPk, operatorId == null ? null
            : String.valueOf(operatorId));
        if (task.version() != cmd.expectedVersion()) {
            // 与字段编辑同一种冲突：带上服务端当前快照，前端才能弹三列对比
            throw new BusinessException(ErrorCode.E30220)
                .withData(TaskConflictPayload.of(task, cmd.expectedVersion()));
        }
        if (task.wbsCode() == null) {
            throw new BusinessException(ErrorCode.E30207, "wbs_code 为空");
        }

        // 七道闸门：同计划 / 目标存在 / 不成环 / 深度 / 里程碑 / 锁定 / 位置合法
        validator.validateMove(task, cmd.newParentPk(), cmd.newSortNo());

        Task target = cmd.newParentPk() == null ? null : loadTask(cmd.newParentPk());
        Long oldParent = task.parentId();
        WbsCode oldCode = task.wbsCode();

        // 先挂到末尾：目标位置由后面的显式重排决定，不靠 sort_no 平局
        int appendSort = taskRepo.countChildren(plan.id(), cmd.newParentPk()) + 1;
        WbsCode appendCode = target == null
            ? WbsCode.root(appendSort)
            : target.wbsCode().child(appendSort);

        task.moveTo(cmd.newParentPk(), target == null ? null : target.planId(),
            appendCode, appendSort);
        taskRepo.save(task);

        int affected = 1;
        // 被移动节点自己的 code 已写入；子树前缀还停在旧值，一条 SQL 换掉
        affected += orchestrator.rewriteSubtree(plan.id(), oldCode, appendCode, task.id());

        // 目标父下：把移动节点插到目标位置再整体重排
        List<Long> newOrder = childPks(plan.id(), cmd.newParentPk());
        newOrder.remove(task.id());
        int insertAt = Math.min(cmd.newSortNo() - 1, newOrder.size());
        newOrder.add(insertAt, task.id());
        affected += orchestrator.reorder(plan.id(), cmd.newParentPk(), newOrder);

        // 旧父下：留下空洞，需要紧凑化（跨父移动时才有影响）
        if (!Objects.equals(oldParent, cmd.newParentPk())) {
            List<Long> oldOrder = childPks(plan.id(), oldParent);
            if (!oldOrder.isEmpty()) {
                affected += orchestrator.reorder(plan.id(), oldParent, oldOrder);
            }
        }

        // 重排走的是批量 SQL（不递增 version），内存里的 task 还是"挂末尾"的 code，
        // 回读一次拿真实结果——这里不允许猜
        String finalWbs = taskRepo.findById(task.id())
            .map(t -> t.wbsCode().value())
            .orElse(appendCode.value());
        return new TaskMoved(task.id(), finalWbs, affected);
    }

    /** A-06：按给定顺序批量重排某父节点下的直接子任务。 */
    @Transactional
    public ReorderResult reorder(Long planId, Long parentPk, List<Long> orderedTaskPks) {
        loadEditablePlan(planId);
        if (parentPk != null) {
            Task parent = loadTask(parentPk);
            if (!Objects.equals(parent.planId(), planId)) {
                throw new BusinessException(ErrorCode.E30201);
            }
        }
        int affected = orchestrator.reorder(planId, parentPk, orderedTaskPks);
        return new ReorderResult(affected);
    }

    // ------------------------------------------------------------------

    private List<Long> childPks(Long planId, Long parentPk) {
        List<Long> pks = new ArrayList<>();
        for (Task child : taskRepo.findByParent(planId, parentPk)) {
            pks.add(child.id());
        }
        return pks;
    }

    private Plan loadEditablePlan(Long planId) {
        Plan plan = planRepo.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        plan.ensureStructuralChangeAllowed();
        return plan;
    }

    private Task loadTask(Long taskPk) {
        if (taskPk == null) {
            throw new BusinessException(ErrorCode.E30222);
        }
        return taskRepo.findById(taskPk)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30222));
    }

    /** A-05 响应载体。 */
    public record TaskMoved(Long taskPk, String wbsCode, int affectedTaskCount) {
    }

    /** A-06 响应载体。 */
    public record ReorderResult(int affectedTaskCount) {
    }
}
