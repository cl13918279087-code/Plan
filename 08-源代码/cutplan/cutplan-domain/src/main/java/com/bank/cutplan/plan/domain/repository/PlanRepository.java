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
}
