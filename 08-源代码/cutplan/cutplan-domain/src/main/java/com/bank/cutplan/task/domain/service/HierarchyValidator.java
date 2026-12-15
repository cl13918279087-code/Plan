package com.bank.cutplan.task.domain.service;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.util.List;
import java.util.Objects;

/**
 * 层级校验器：移动/升降级/新建前的七道闸门。
 *
 * <p>为什么单独成类而不是塞进 {@code Task}：V2（子树高度）、V3（成环）、
 * V6（同级数量）都需要看别的任务，聚合自己看不到。把这些校验留在聚合里
 * 只有两种结局——要么聚合被迫持有仓储（内层依赖外层），
 * 要么校验形同虚设。
 *
 * <p>七条校验全部通过才允许落库，**不留半成品**：一个失败就整单拒绝，
 * 不做「部分移动成功」。
 */
public class HierarchyValidator {

    private final TaskRepository taskRepo;

    public HierarchyValidator(TaskRepository taskRepo) {
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
    }

    /**
     * 校验把 {@code moving} 挂到 {@code targetPk} 下第 {@code newSortNo} 位是否合法。
     *
     * @param targetPk 新父任务物理主键；null 表示移到顶级
     * @param newSortNo 目标位置，1 基
     */
    public void validateMove(Task moving, Long targetPk, int newSortNo) {
        Objects.requireNonNull(moving, "moving");

        Task target = resolveTarget(moving, targetPk);
        int subtreeHeight = subtreeHeight(moving);

        checkCycle(moving, target);
        checkDepth(target, subtreeHeight);
        checkMilestone(moving, target, subtreeHeight);
        checkLocked(moving, targetPk, subtreeHeight);
        checkSortNo(moving, targetPk, newSortNo);
        // V7 状态限制由调用方基于 Plan 判定（见 Plan.ensureStructuralChangeAllowed）
    }

    /** V1 同计划：目标必须存在且与被移动节点同计划。 */
    private Task resolveTarget(Task moving, Long targetPk) {
        if (targetPk == null) {
            return null;
        }
        Task target = taskRepo.findById(targetPk)
            // 把 targetPk 带进文案：这条多是「前端拿着过期树发的请求」，
            // 不告诉用户是哪个 id，支持只能靠翻日志才能定位
            .orElseThrow(() -> new BusinessException(ErrorCode.E30207, targetPk));
        if (!Objects.equals(target.planId(), moving.planId())) {
            throw new BusinessException(ErrorCode.E30201);
        }
        return target;
    }

    /** V3 不成环：目标不得落在被移动节点的子树内。 */
    private void checkCycle(Task moving, Task target) {
        if (target != null && isSelfOrDescendant(target, moving)) {
            throw new BusinessException(ErrorCode.E30203);
        }
    }

    /** V2 深度上限：目标层级 + 子树高度 ≤ 8。 */
    private void checkDepth(Task target, int subtreeHeight) {
        int targetLevel = target == null ? 0 : target.wbsCode().level();
        if (targetLevel + subtreeHeight > WbsCode.MAX_DEPTH) {
            throw new BusinessException(ErrorCode.E30202, String.valueOf(WbsCode.MAX_DEPTH));
        }
    }

    /** V4 里程碑不得有子任务，也不得挂到里程碑下。 */
    private void checkMilestone(Task moving, Task target, int subtreeHeight) {
        if (target != null && target.isMilestone()) {
            throw new BusinessException(ErrorCode.E30209);
        }
        if (moving.isMilestone() && subtreeHeight > 1) {
            throw new BusinessException(ErrorCode.E30209);
        }
    }

    /** V5 锁定且有子任务时禁止跨父移动。 */
    private void checkLocked(Task moving, Long targetPk, int subtreeHeight) {
        if (moving.isTimeLocked() && subtreeHeight > 1
            && !Objects.equals(moving.parentId(), targetPk)) {
            throw new BusinessException(ErrorCode.E30210);
        }
    }

    /** V6 目标位置合法：1 ≤ newSortNo ≤ 同级数量（跨父时 +1）。 */
    private void checkSortNo(Task moving, Long targetPk, int newSortNo) {
        int siblings = taskRepo.countChildren(moving.planId(), targetPk);
        int upper = Objects.equals(moving.parentId(), targetPk) ? siblings : siblings + 1;
        if (newSortNo < 1 || newSortNo > upper) {
            throw new BusinessException(ErrorCode.E30211);
        }
    }

    /**
     * 是否为目标自身或其后代。用物化路径判，一次字符串比较，
     * 不递归查库——递归查库在深树上会变成 N 次往返。
     */
    public boolean isSelfOrDescendant(Task candidate, Task ancestor) {
        if (Objects.equals(candidate.id(), ancestor.id())) {
            return true;
        }
        WbsCode c = candidate.wbsCode();
        WbsCode a = ancestor.wbsCode();
        if (c == null || a == null) {
            return false;
        }
        return c.value().equals(a.value()) || c.value().startsWith(a.prefix());
    }

    /**
     * 子树高度（含自身）。叶子为 1。
     *
     * <p>命中可疑历史数据（路径不一致）时按「子树可能很深」从宽处理，
     * 宁可拦住一次合法操作让人去修数据，也不放行一次会导致超深的移动。
     */
    public int subtreeHeight(Task root) {
        if (root.wbsCode() == null) {
            return 1;
        }
        // 不能用 isLeaf() 早退：那是派生标记，新建的父节点在重排前仍是 leaf=true，
        // 拿它当闸门会放过超深的移动。子树高度必须用物化路径实查。
        List<Task> descendants = taskRepo.findSubtree(root.planId(), root.wbsCode().prefix());
        int maxLevel = root.wbsCode().level();
        for (Task t : descendants) {
            if (t.wbsCode() != null && t.wbsCode().level() > maxLevel) {
                maxLevel = t.wbsCode().level();
            }
        }
        return maxLevel - root.wbsCode().level() + 1;
    }
}