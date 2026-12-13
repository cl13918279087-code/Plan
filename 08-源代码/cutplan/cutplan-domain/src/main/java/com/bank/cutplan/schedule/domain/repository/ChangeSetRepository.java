package com.bank.cutplan.schedule.domain.repository;

import com.bank.cutplan.schedule.domain.model.ChangeSet;
import java.util.List;
import java.util.Optional;

/**
 * 变更集仓储（T-S2-08）。
 *
 * <p>写只有一个入口 {@link #save}：变更集与明细必须同一次事务落库，
 * 否则会出现「有变更集没有明细」的半截记录，撤销时无法回退。
 *
 * <p>撤销栈的取数在仓储层用一个受限查询完成，而不是把全部历史读进内存再过滤：
 * 一个计划可能积累上千个变更集，内存里翻页会随使用时长越来越慢。
 */
public interface ChangeSetRepository {

    /**
     * 保存变更集及其明细。
     *
     * <p>保存后回填主键与创建时间，并让每条明细带上 {@code changeSetId}。
     */
    void save(ChangeSet changeSet);

    /** 按主键取（含明细）。 */
    Optional<ChangeSet> findById(Long changeSetId);

    /** 某计划的最近变更集，按时间倒序，{@code limit} 控制条数（列表页/审计用）。 */
    List<ChangeSet> findRecent(Long planId, int limit);

    /**
     * 撤销栈栈顶：该计划最近一个「可撤销」的变更集。
     *
     * <p>已撤销的（{@code undone_by} 非空）与撤销自身（{@code cause = 'UNDO'}）跳过，
     * 否则连续撤销会把撤销动作本身再撤销一次。
     */
    Optional<ChangeSet> findUndoableTop(Long planId);

    /**
     * 某计划最近的原始变更集（{@code cause != 'UNDO'}），按创建时间升序。
     *
     * <p>撤销栈的深度判定要用它：可撤销步数按「原始变更集的倒数第 N 个」算，
     * 而不是按「还没被撤销的有几个」算——后者会随回退滑动，永远不会触发上限。
     *
     * @param limit 最多返回多少个（倒序取最近 N 个，再反转为升序）
     */
    List<ChangeSet> findRecentOriginals(Long planId, int limit);

    /** 某变更集之后还有多少次变更（撤销预览里提示「之后还有 N 次改动」）。 */
    int countAfter(Long planId, Long changeSetId);

    /** 标记被撤销（写 {@code undone_by}）。唯一约束保证一个变更只能被撤销一次。 */
    void markUndone(Long changeSetId, Long undoChangeSetId);
}
