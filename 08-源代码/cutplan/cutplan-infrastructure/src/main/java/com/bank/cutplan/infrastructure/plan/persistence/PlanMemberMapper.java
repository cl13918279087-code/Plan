package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.plan.domain.PlanRole;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Results;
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

    /** 按 userId 升序列出计划全部成员（模板导出用，S-20b2b）。 */
    @Select("SELECT id, plan_id, user_id, role, data_scope FROM plan_member "
        + "WHERE plan_id = #{planId} ORDER BY user_id")
    @Results(id = "memberRow", value = {
        @Result(column = "id", property = "id"),
        @Result(column = "plan_id", property = "planId"),
        @Result(column = "user_id", property = "userId"),
        @Result(column = "role", property = "role"),
        @Result(column = "data_scope", property = "dataScope")
    })
    List<MemberRow> listByPlan(@Param("planId") long planId);

    /** 成员查询行（字段直接映射给 MyBatis）。 */
    class MemberRow {
        public long id;
        public long planId;
        public long userId;
        public String role;
        public String dataScope;
    }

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
