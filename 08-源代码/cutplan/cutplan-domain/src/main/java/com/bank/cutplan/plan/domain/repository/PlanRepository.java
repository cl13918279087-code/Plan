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
     * 新建计划（S-20b3a：套用模板实例化需要一条真正的落库写入口）。
     *
     * <p>计划编号 {@code uk_plan_code} 是全局唯一：撞号时抛
     * {@code BusinessException(E20005)}，不把唯一约束异常当 500 抛给调用方。
     * 新计划一律以 {@code DRAFT} 落库（不继承模板来源计划的状态，
     * 否则套用出一个「已归档」的新计划，任务一条也改不了）。
     *
     * @param plan        待落库的聚合根（id 为空）
     * @param operatorId  创建人
     * @return 新计划主键（同时回填 {@code plan} 的身份）
     */
    default long insert(Plan plan, long operatorId) {
        // 默认实现故意失败（同 bumpVersion）：测试里的只读替身不必实现写入口，
        // 但生产实现漏掉它时必须当场炸，而不是悄悄返回 0 被当成「建好了」。
        throw new UnsupportedOperationException("该实现未支持计划创建：" + getClass().getName());
    }

    /**
     * 回写计划默认日历（S-20b3b2a：套用模板实例化「插 plan 占位 → 插日历 → 回写」的第三跳）。
     *
     * <p>为什么需要它：{@code plan.calendar_id} 是 NOT NULL 且<b>无外键</b>，而
     * {@code plan_calendar.plan_id} 有外键指向 {@code plan}——两者互为前置。落库顺序只能是
     * 「先用占位值插 plan 换主键 → 在新主键下插日历 → 回写真实 calendar_id」。
     *
     * <p>只改 {@code calendar_id}，不动 {@code plan_version}：日历挂接不改变依赖图，
     * 拓扑序缓存无须失效；也不改状态。
     *
     * @param planPk     计划主键
     * @param calendarId 新日历主键（非空；列上有 NOT NULL 约束）
     * @param operatorId 操作人
     * @return 影响行数；0 表示计划不存在或已软删（调用方应报 E20002，不得当成功）
     */
    default int updateCalendarId(Long planPk, Long calendarId, long operatorId) {
        // 默认实现故意失败（同 insert/bumpVersion）：只读替身不必实现写入口，
        // 但生产实现漏掉它时必须当场炸，而不是返回 0 被理解成「计划已删除」。
        throw new UnsupportedOperationException("该实现未支持回写计划日历：" + getClass().getName());
    }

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
