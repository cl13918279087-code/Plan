package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.plan.domain.PlanRole;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 计划成员读取（T-S4-05）。
 *
 * <p>只读：成员变动属于计划管理流程，导入侧只关心「这个人在这个计划里是什么角色」。
 */
@Mapper
public interface PlanMemberMapper {

    @Select("SELECT role AS role FROM plan_member WHERE plan_id = #{planId} AND user_id = #{userId}")
    String findRole(@Param("planId") long planId, @Param("userId") long userId);

    /** 角色字符串还原；未知角色按「无权限」处理，不当成某个有权限的角色。 */
    default PlanRole toRole(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return PlanRole.valueOf(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
