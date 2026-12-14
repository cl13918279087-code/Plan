package com.bank.cutplan.plan.domain.repository;

import com.bank.cutplan.plan.domain.PlanRole;
import java.util.Optional;

/**
 * 计划成员仓储端口（T-S4-05）。
 *
 * <p>存在的理由只有一个：REPLACE 策略只允许管理员用（DD-7）。
 * 「管理员」不是登录态里的一个标志位，而是计划内的角色——
 * 同一个人在 A 计划是负责人、在 B 计划可能只是只读，
 * 所以判定必须落到 {@code plan_member} 这张表上。
 */
public interface PlanMemberRepository {

    /**
     * 取用户在计划里的角色。
     *
     * @param planId 计划
     * @param userId 用户
     * @return 角色；不是该计划成员时为空
     */
    Optional<PlanRole> findRole(long planId, long userId);
}
