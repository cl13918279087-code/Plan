package com.bank.cutplan.plan.domain.repository;

import com.bank.cutplan.plan.domain.Plan;
import java.util.Optional;

/**
 * 计划仓储端口。
 *
 * <p>任务侧的所有结构操作都要先读计划：状态决定能不能改结构（{@code PlanStatus}），
 * 日历决定排程口径。所以这个端口只提供"按主键取整个计划"，
 * 不做条件查询——计划列表属于展示需求，不该长在领域端口上。
 */
public interface PlanRepository {

    Optional<Plan> findById(Long planPk);

    /**
     * 结构代次自增（依赖图变更后调用）。
     *
     * <p>只做一件事：把 {@code plan_version} 加一。它不参与任务级的乐观锁，
     * 只是「这张图变过了」的跨实例凭证——拓扑序缓存以它为命中判据，
     * 不落库就等于缓存永不失效（L-80）。
     *
     * <p>用 {@code plan_version + 1} 而不是「读出来再加一写回」：
     * 两个实例同时改依赖时，前者不会把后者的自增冲掉。
     *
     * @return 影响行数；0 表示计划已被删除（调用方应报 E20002 而不是静默成功）
     */
    default int bumpVersion(Long planPk, long operatorId) {
        // 默认实现故意失败，不返回 0：返回 0 会被上层理解成「计划已删除」，
        // 也可能被忽略成「没推进就算了」——两种都让缓存键悄悄停在旧值。
        throw new UnsupportedOperationException("该实现未支持结构代次自增：" + getClass().getName());
    }
}
