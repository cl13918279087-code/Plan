package com.bank.cutplan.plan.domain.repository;

import com.bank.cutplan.plan.domain.PlanView;
import java.util.List;
import java.util.Optional;

/**
 * 我的视图仓储端口（S-30c，需求 4.17.4）。
 *
 * <p>所有查询都带 {@code ownerId}：可见性是「每人一份」，不存在按 id 单查的口子——
 * 一旦提供 {@code findById(id)}，上层很容易忘了再核一次 owner 就把别人的视图返回出去。
 */
public interface PlanViewRepository {

    /** 某人在某计划下的全部未删视图，按名称稳定排序。 */
    List<PlanView> listByOwner(long planId, long ownerId);

    /** 同一人同计划同名的未删视图（覆盖保存用）。 */
    Optional<PlanView> findByOwnerAndName(long planId, long ownerId, String name);

    /** 插入新视图，返回带库生成主键的实例。 */
    PlanView insert(PlanView view, long operatorId);

    /** 覆盖条件（按 id + ownerId 限定，不属于本人时影响 0 行）。 */
    int updateCriteria(long id, long ownerId, String criteria, long operatorId);

    /** 软删（按 id + ownerId 限定，不属于本人时影响 0 行）。 */
    int softDelete(long id, long ownerId, long operatorId);
}