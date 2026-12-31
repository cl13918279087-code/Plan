package com.bank.cutplan.task.domain.service;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import com.bank.cutplan.task.domain.repository.WbsUpdate;
import java.util.ArrayList;
import java.util.Collections;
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
        List<WbsUpdate> updates = computeReindex(planId, changedParentPks);
        if (updates.isEmpty()) {
            return 0;
        }
        taskRepo.updateWbsBatch(updates);
        return updates.size();
    }

    /**
     * 算出重排更新但不落库。拆出来是为了让 {@link #reorder} 能拿到具体主键去重计数——
     * 「改位置」与「重算编号」两步作用于同一批节点，各计一次会把 2 个节点报成 4 个。
     */
    private List<WbsUpdate> computeReindex(Long planId, Set<Long> changedParentPks) {
        Objects.requireNonNull(planId, "planId");
        if (changedParentPks == null || changedParentPks.isEmpty()) {
            return List.of();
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
            return List.of();
        }
        return updates;
    }

    /**
     * 子树前缀重写：被移动节点换父后，其整棵子树的 {@code wbs_code} 前缀都要换。
     * 一条 SQL 完成，不逐条查。
     *
     * <p>前缀一律带结尾点号下发（{@code "1."} 而不是 {@code "1"}）：仓储层是
     * {@code LIKE 前缀 || '%'} 的通配匹配，不带点号时 {@code "1"} 会连 {@code "12"}、
     * {@code "12.1"} 这些**同号段兄弟**一起命中改号，层级还会被多算一级（撞 {@code ck_level}
     * 上限或 {@code E30202}）。带点号后只匹配真正的子孙，与删除子树的边界口径一致。
     *
     * @return 实际改写的行数
     */
    public int rewriteSubtree(Long planId, WbsCode oldPrefix, WbsCode newPrefix, Long excludePk) {
        Objects.requireNonNull(planId, "planId");
        if (oldPrefix == null || newPrefix == null) {
            return 0;
        }
        if (oldPrefix.equals(newPrefix)) {
            return 0;
        }
        return taskRepo.rewriteSubtreePrefix(planId, oldPrefix.value() + ".",
            newPrefix.value() + ".", excludePk);
    }

    /**
     * 按给定顺序重排某父节点下的直接子节点，并向下级联重写子树编号（A-06 批量排序的核心）。
     *
     * <p>分两步走，而不是直接写最终 code：
     * <ol>
     *   <li>先把 {@code sort_no} 改成目标顺序（不碰 {@code wbs_code}）；</li>
     *   <li>再调 {@link #reindex} 按当前顺序重算编号——级联逻辑只此一份。</li>
     * </ol>
     * <p>为什么不直接算最终 code 批量写：交换两个兄弟时，
     * 若先把 A 改成 B 的旧 code，就与尚未改名的 B 撞上；
     * 先改顺序、再统一重算是唯一不需要临时占位的做法。
     *
     * @param orderedPks 目标顺序的子任务主键，必须与现有子节点集合**完全一致**（不允许漏传或多传）
     * @return 编号或位置实际变化的节点数
     */
    public int reorder(Long planId, Long parentPk, List<Long> orderedPks) {
        Objects.requireNonNull(planId, "planId");
        if (orderedPks == null || orderedPks.isEmpty()) {
            throw new BusinessException(ErrorCode.E10001, "orderedTaskPks 不能为空");
        }
        List<Task> children = taskRepo.findByParent(planId, parentPk);
        Set<Long> existing = new HashSet<>();
        for (Task c : children) {
            existing.add(c.id());
        }
        if (orderedPks.size() != children.size() || !existing.equals(new HashSet<>(orderedPks))) {
            // 漏传会让未列出的节点被挤到末尾；多传或重复会做出意想不到的编号，两者都拒绝
            throw new BusinessException(ErrorCode.E10001,
                "orderedTaskPks 必须与该父节点下的全部子任务一一对应");
        }

        List<WbsUpdate> sortOnly = new ArrayList<>();
        for (int i = 0; i < orderedPks.size(); i++) {
            Long pk = orderedPks.get(i);
            int newSort = i + 1;
            for (Task c : children) {
                if (c.id().equals(pk) && c.sortNo() != newSort) {
                    // 先只改位置，code 保持原值；下一行的 reindex 会算出最终编号
                    sortOnly.add(new WbsUpdate(pk, c.wbsCode(), newSort));
                }
            }
        }
        if (!sortOnly.isEmpty()) {
            taskRepo.updateWbsBatch(sortOnly);
        }
        // 两步作用于同一批节点：去重后才是「实际变化了几个节点」
        Set<Long> touched = new HashSet<>();
        for (WbsUpdate u : sortOnly) {
            touched.add(u.taskPk());
        }
        List<WbsUpdate> renumbered = computeReindex(planId,
            new HashSet<>(Collections.singletonList(parentPk)));
        for (WbsUpdate u : renumbered) {
            touched.add(u.taskPk());
        }
        if (!renumbered.isEmpty()) {
            taskRepo.updateWbsBatch(renumbered);
        }
        return touched.size();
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