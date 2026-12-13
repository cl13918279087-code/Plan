package com.bank.cutplan.task.domain.repository;

import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.WbsCode;
import java.util.List;
import java.util.Optional;

/**
 * 任务仓储端口（domain 侧定义，infrastructure 实现）。
 *
 * <p>刻意只暴露领域需要的查询，不提供「按任意条件查」——
 * 一旦开了通用条件查询，业务逻辑会慢慢从领域对象漏到 SQL 里。
 */
public interface TaskRepository {

    Optional<Task> findById(Long taskPk);

    Optional<Task> findByTaskId(String taskId);

    /** 编号是否已被在册任务占用（取号与手工指定时校验）。 */
    boolean existsByTaskId(String taskId);

    /** 某父下的直接子任务，按 sort_no 升序；parentId 为 null 表示顶级。 */
    List<Task> findByParent(Long planId, Long parentId);

    /** 整棵树（构建内存图排程用）。 */
    List<Task> findByPlan(Long planId);

    /** 子树查询：wbs_code 以 prefix 开头的全部任务（物化路径，一次扫描）。 */
    List<Task> findSubtree(Long planId, String prefix);

    /** 新建返回主键；更新按主键写回并校验 version。 */
    Long save(Task task);

    /** 分片批量写，单片上限 500（避免长事务与参数上限）。 */
    void saveAll(List<Task> tasks);

    /** 批量改 WBS 位置，不递增 version。 */
    void updateWbsBatch(List<WbsUpdate> updates);

    /**
     * 子树前缀重写：一条 SQL 完成，不做 N 次查询。
     *
     * @return 实际改写的行数（供接口回传「影响 N 个节点」）
     */
    int rewriteSubtreePrefix(Long planId, String oldPrefix, String newPrefix, Long excludePk);

    /** 同步汇总标记。 */
    void markSummary(Long taskPk, boolean summary);

    /**
     * 软删整棵子树（含自身）。一条 SQL 完成。
     *
     * <p>为什么不做 N 次 {@code save}：1000 节点的子树就是 1000 次往返 + 1000 次乐观锁校验，
     * 而删除是单方面的意图，不与其他人的修改协商——它是「整棵树一起消失」，中途失败没有意义。
     *
     * @param wbsPrefix 自身 {@code WbsCode.value()}（不带结尾点）；内部按 {@code 值} 或 {@code 值.} 前缀匹配，
     *                  不会误伤 {@code 1.2} vs {@code 1.20}
     * @return 实际删除的行数
     */
    int markDeletedSubtree(Long planId, String wbsPrefix);

    /** 同级子任务数量（校验目标位置合法用）。 */
    int countChildren(Long planId, Long parentId);

    /**
     * 批量判断哪些父节点还有子任务（树懒加载算 {@code hasChildren} 用）。
     *
     * <p>为什么不在循环里逐个 {@code countChildren}：一层 200 个节点就是 200 次往返，
     * 正好坐在首屏关键路径上。一次 IN 查询拿到全部「有孩子」的父主键，
     * 调用方再本地判存在性。
     *
     * @param parentPks 待判断的父主键集合
     * @return 其中确实有在册子任务的主键（不含 null）
     */
    java.util.Set<Long> findParentIdsWithChildren(Long planId, java.util.Collection<Long> parentPks);

    /** 该任务的最新 WBS，用于判断前缀是否需要重写。 */
    Optional<WbsCode> findWbsCode(Long taskPk);
}