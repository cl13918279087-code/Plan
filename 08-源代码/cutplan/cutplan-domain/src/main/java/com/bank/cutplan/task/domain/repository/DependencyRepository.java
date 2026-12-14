package com.bank.cutplan.task.domain.repository;

import com.bank.cutplan.task.domain.model.Dependency;
import java.util.Collection;
import java.util.List;

/**
 * 依赖关系仓储。
 *
 * <p>只有查询与增删，没有 update：一期改依赖的唯一方式是「删旧的、加新的」。
 * 让依赖可原地修改，等于允许前置/后继被替换，而环检测是在加之前做的——
 * 原地改就绕过了检测闸门。
 */
public interface DependencyRepository {

    /** 建图全量：一次取一个计划的所有边。5000 任务 / 15000 依赖量级下必须批量取。 */
    List<Dependency> findByPlan(Long planId);

    /** 某任务的全部入边（它是后继）。 */
    List<Dependency> findBySuccessor(Long planId, Long taskPk);

    /** 某任务的全部出边（它是前置）。 */
    List<Dependency> findByPredecessor(Long planId, Long taskPk);

    /**
     * 新增依赖。
     *
     * <p>重复依赖由数据库唯一约束 {@code uk_dep(predecessor_id, successor_id)} 兜底，
     * 违反时抛 E30303。应用层可以先 {@link #exists} 做一次友好提示，
     * 但最终裁判必须是约束——先查后插在并发下必然漏。
     */
    void save(Dependency dep);

    /** 相同两端是否已存在依赖。 */
    boolean exists(Long planId, Long predecessorId, Long successorId);

    /**
     * 删除指定两端的一条依赖。
     *
     * @return 实际删除条数（0 表示本来就不存在，调用方据此报 E30304）
     */
    int delete(Long planId, Long predecessorId, Long successorId);

    /**
     * 删除给定任务集合相关的全部依赖（内部边与外部边一起删）。
     *
     * @return 实际删除条数
     */
    int deleteByTaskIds(Long planId, Collection<Long> taskPks);
}
