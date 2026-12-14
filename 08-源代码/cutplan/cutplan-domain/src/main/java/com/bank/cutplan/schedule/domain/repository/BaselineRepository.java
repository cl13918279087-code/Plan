package com.bank.cutplan.schedule.domain.repository;

import com.bank.cutplan.schedule.domain.model.Baseline;
import java.util.List;
import java.util.Optional;

/**
 * 基线仓储（T-S4-06）。
 *
 * <p>刻意不提供 {@code update(baseline)}：基线的生命周期只有「发布」与「撤销」两个动作，
 * 通用的整体保存接口会让「改一条历史基线」变成一次随手可做的事——而历史基线一旦能被编辑，
 * 偏差对比就失去意义。
 */
public interface BaselineRepository {

    /** 当前生效基线；没有则为空。 */
    Optional<Baseline> findActive(long planId);

    /** 下一个基线序号（同计划内 max+1）。 */
    int nextBaselineNo(long planId);

    /** 插入新基线，回填自增主键。 */
    Baseline insert(Baseline baseline);

    /** 撤销指定基线；返回受影响行数（0 表示已被别人撤销，调用方应视为冲突）。 */
    int revoke(long baselineId, long operatorId, java.time.Instant at, String reason);

    /** 按发布时间倒序列出全部基线。 */
    List<Baseline> listByPlan(long planId);
}
