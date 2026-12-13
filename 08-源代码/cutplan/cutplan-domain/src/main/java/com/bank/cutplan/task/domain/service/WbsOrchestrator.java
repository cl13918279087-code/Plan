package com.bank.cutplan.task.domain.service;

import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import com.bank.cutplan.task.domain.repository.WbsUpdate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * WBS 编排器：{@code wbs_code} 与 {@code sort_no} 的**唯一写入口**。
 *
 * <p>任何业务代码都不得直接 UPDATE 这两个字段。它只做结构维护，
 * 绝不碰时间字段、绝不发时间事件——这是「拖位置不重排」的实现保证。
 *
 * <p>数据模型是邻接表 + 物化路径：{@code parent_id} 说父子关系（写入便宜），
 * {@code wbs_code} 说路径与顺序（读便宜，子树一个 LIKE 搞定）。
 * 两者必须一致，不一致由巡检兜底（I-10）。
 */
public class WbsOrchestrator {

    private final TaskRepository taskRepo;

    public WbsOrchestrator(TaskRepository taskRepo) {
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
    }

    /**
     * 重排受影响父节点下的所有子节点位置。
     *
     * <p>自顶向下逐层重写：父层的序号变了，子层的前缀就得跟着变，
     * 倒过来做会产生一轮无用功。
     *
     * @param changedParentPks 发生增删移动的父节点主键集合；含 null 表示顶级
     * @return 实际发生变化的更新条数
     */
    public int reindex(Long planId, Set<Long> changedParentPks) {
        Objects.requireNonNull(planId, "planId");
        if (changedParentPks == null || changedParentPks.isEmpty()) {
            return 0;
        }
        List<WbsUpdate> updates = new ArrayList<>();

        // 逐层向下：父层序号变了，子层前缀就得跟着变；
        // 所以只处理传入的父节点是不够的——父节点换了 code，它的整棵子树都要重排。
        // 用队列按层推进（不能用 ArrayDeque，因为顶级父用 null 表示）。
        List<Long> queue = new ArrayList<>(expandToRoots(planId, changedParentPks));
        Set<Long> visited = new HashSet<>();
        // 批量写在最后才落库，所以下层计算不能从储物里读父的新 code，必须读这份内存真相
        Map<Long, WbsCode> resolved = new HashMap<>();

        for (int qi = 0; qi < queue.size(); qi++) {
            Long parentPk = queue.get(qi);
            if (!visited.add(parentPk)) {
                continue;
            }
            WbsCode parentCode = parentPk == null
                ? null
                : resolved.computeIfAbsent(parentPk,
                    pk -> taskRepo.findById(pk).map(Task::wbsCode).orElse(null));
            List<Task> children = taskRepo.findByParent(planId, parentPk);
            boolean parentCodeChanged = false;
            int i = 1;
            for (Task child : children) {
                int newSort = i++;
                WbsCode newCode = parentCode == null
                    ? WbsCode.root(newSort)
                    : parentCode.child(newSort);
                if (child.sortNo() != newSort || !newCode.equals(child.wbsCode())) {
                    if (!newCode.equals(child.wbsCode())) {
                        parentCodeChanged = true;
                    }
                    resolved.put(child.id(), newCode);
                    updates.add(new WbsUpdate(child.id(), newCode, newSort));
                }
            }
            if (parentPk != null) {
                taskRepo.markSummary(parentPk, !children.isEmpty());
            }
            if (parentCodeChanged) {
                for (Task child : children) {
                    queue.add(child.id());
                }
            }
        }

        if (updates.isEmpty()) {
            return 0;
        }
        taskRepo.updateWbsBatch(updates);
        return updates.size();
    }

    /**
     * 子树前缀重写：被移动节点换父后，其整棵子树的 {@code wbs_code} 前缀都要换。
     * 一条 SQL 完成，不逐条查。
     */
    public void rewriteSubtree(Long planId, WbsCode oldPrefix, WbsCode newPrefix, Long excludePk) {
        Objects.requireNonNull(planId, "planId");
        if (oldPrefix == null || newPrefix == null) {
            return;
        }
        if (oldPrefix.equals(newPrefix)) {
            return;
        }
        taskRepo.rewriteSubtreePrefix(planId, oldPrefix.value(), newPrefix.value(), excludePk);
    }

    /** 向上展开到根，得到需要重排的全部父节点。 */
    private Set<Long> expandToRoots(Long planId, Set<Long> seeds) {
        Set<Long> result = new HashSet<>();
        for (Long seed : seeds) {
            Long cur = seed;
            int guard = 0;
            while (cur != null && result.add(cur)) {
                if (++guard > WbsCode.MAX_DEPTH + 1) {
                    // 数据成环时的保险，避免死循环把线程挂住
                    break;
                }
                Long pk = cur;
                cur = taskRepo.findById(pk).map(Task::parentId).orElse(null);
            }
            result.add(null);   // 顶级始终参与，顶级序号也可能变化
        }
        return result;
    }

}