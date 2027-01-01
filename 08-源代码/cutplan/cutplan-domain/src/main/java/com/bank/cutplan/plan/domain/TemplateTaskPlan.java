package com.bank.cutplan.plan.domain;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.WbsCode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 模板骨架 → 新计划任务树的「落库顺序与位置」规划（需求 4.22，S-20b3b2b2）。
 *
 * <p>模板里的 {@code ref} 只是骨架内部的引用标识（导出时是来源计划主键），
 * 不能直接当新任务的 {@code task_id}；落库时必须重新取号、重新排 WBS。
 * 本类只做纯规划：<b>不取号、不落库</b>，产出的节点按「父先于子」的前序排列，
 * 调用方顺着列表逐条插入即可，插父时子还没插，不存在悬挂的 {@code parent_id}。
 *
 * <p>重排口径：
 * <ul>
 *   <li><b>sortNo 紧凑化</b>：同一父下的子任务按模板 {@code sortNo} 升序（同值保持模板原序），
 *       从 1 连续编号——新计划不留来源计划的历史空洞（老计划删过节点就会有空洞）。</li>
 *   <li><b>WBS 重算</b>：顶级取 {@code WbsCode.root(序号)}、其余取父 {@code child(序号)}；
 *       层级超过 8 由 {@link WbsCode#child(int)} 抛 {@code E30202}，不静默截断。</li>
 *   <li><b>summary 判定</b>：有子任务即汇总（与 {@code DurationAggregator} 的「有子即汇总」同口径），
 *       不看模板里来源任务当时的 is_summary——来源若有孤儿子节点已不可能（骨架校验会拒）。</li>
 * </ul>
 */
public final class TemplateTaskPlan {

    /**
     * 一个新任务节点的落库规划。
     *
     * @param ref             骨架引用标识（调用方据此回填 {@code ref → 新主键}）
     * @param parentRef       父节点引用；null 表示顶级
     * @param name            任务名称（原样，不重命名）
     * @param durationMinutes 工期（分钟）；里程碑为 0
     * @param milestone       是否里程碑
     * @param summary         是否汇总（由有无子任务推导）
     * @param wbsCode         新 WBS 编码（已紧凑化）
     * @param sortNo          新同级序号（从 1 连续）
     * @param active          是否活动（G-93-1）；老骨架缺键视为 true
     */
    public record Node(String ref, String parentRef, String name, int durationMinutes,
                       boolean milestone, boolean summary, String wbsCode, int sortNo,
                       boolean active) {
    }

    private TemplateTaskPlan() {
    }

    /**
     * 把骨架任务排成「父先于子」的落库序列。
     *
     * @param structure 已校验的模板骨架
     * @return 父先于子的节点列表（不返回 null 元素）
     * @throws BusinessException {@code E30509} 骨架为空或层级成环/有节点不可达；
     *                           {@code E30202} 层级超过 {@link WbsCode#MAX_DEPTH}
     */
    public static List<Node> of(TemplateStructure structure) {
        Objects.requireNonNull(structure, "structure");
        List<TemplateStructure.TemplateTask> tasks =
            structure.tasks == null ? List.of() : structure.tasks;
        if (tasks.isEmpty()) {
            throw new BusinessException(ErrorCode.E30509, "模板骨架至少包含一个任务");
        }
        Map<String, List<TemplateStructure.TemplateTask>> children = new LinkedHashMap<>();
        for (TemplateStructure.TemplateTask t : tasks) {
            children.computeIfAbsent(t.parentRef, k -> new ArrayList<>()).add(t);
        }
        // 稳定排序：sortNo 同值保持模板原序，避免同序号任务落库次序在同模板上漂移
        for (List<TemplateStructure.TemplateTask> siblings : children.values()) {
            siblings.sort((a, b) -> Integer.compare(a.sortNo, b.sortNo));
        }
        List<Node> out = new ArrayList<>(tasks.size());
        Set<String> emitted = new HashSet<>();
        emit(null, null, children, out, emitted);
        if (out.size() != tasks.size()) {
            // 可达性说明：骨架校验（TemplateStructure.validate）已拒绝环与不存在的父引用，
            // 而 codec.read 必调 validate——正常运行到不了这里。若将来有调用方绕过 validate
            // 直接构造 TemplateStructure，此处必须先补用例再放行。
            throw new BusinessException(ErrorCode.E30509, "模板骨架存在不可达任务节点");
        }
        return List.copyOf(out);
    }

    private static void emit(String parentRef, WbsCode parentWbs,
                             Map<String, List<TemplateStructure.TemplateTask>> children,
                             List<Node> out, Set<String> emitted) {
        List<TemplateStructure.TemplateTask> kids = children.get(parentRef);
        if (kids == null) {
            return;
        }
        for (int i = 0; i < kids.size(); i++) {
            TemplateStructure.TemplateTask t = kids.get(i);
            if (!emitted.add(t.ref)) {
                // 可达性说明：同 checkParentAndCycle 的成环拒绝（validate 在前），
                // 此处是防止递归不收敛的防御——成环时不抛就会 StackOverflowError。
                throw new BusinessException(ErrorCode.E30509, "任务层级存在环：" + t.ref);
            }
            int sortNo = i + 1;
            WbsCode wbs = parentWbs == null ? WbsCode.root(sortNo) : parentWbs.child(sortNo);
            List<TemplateStructure.TemplateTask> grand = children.get(t.ref);
            boolean summary = grand != null && !grand.isEmpty();
            out.add(new Node(t.ref, t.parentRef, t.name, t.durationMinutes, t.milestone,
                summary, wbs.value(), sortNo, t.isActive()));
            emit(t.ref, wbs, children, out, emitted);
        }
    }
}
