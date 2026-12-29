package com.bank.cutplan.infrastructure.user.persistence;

import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * {@code app_user} 表映射（切片 S-39）。
 *
 * <p>upsert 的 {@code WHERE} 是这条 SQL 的全部要点，两条都不能少：
 * <ul>
 *   <li>{@code source <> 'MANUAL'}：网关透传<b>只补不改</b>，维护页人工改过的姓名
 *       不得被下一次请求头静默覆写（否则改名看起来「生效了又自己变回去」）</li>
 *   <li>{@code user_name IS DISTINCT FROM}：同名不写（不刷 {@code updated_at}），
 *       否则「本次是否真的写了」这个返回值恒为真，调用方无法据此判断</li>
 * </ul>
 */
@Mapper
public interface AppUserMapper {

    @Insert("INSERT INTO app_user (user_id, user_name, source) VALUES (#{userId}, #{userName}, 'GATEWAY')"
        + " ON CONFLICT (user_id) DO UPDATE SET user_name = excluded.user_name,"
        + " updated_at = now() WHERE app_user.source <> 'MANUAL'"
        + " AND app_user.user_name IS DISTINCT FROM excluded.user_name")
    int upsertGateway(@Param("userId") long userId, @Param("userName") String userName);

    @Select("<script>SELECT user_id AS userId, user_name AS userName FROM app_user"
        + " WHERE user_id IN <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
        + "</script>")
    List<AppUserRow> findNames(@Param("ids") Collection<Long> ids);

    /** 行载体：只取编号与姓名两列。 */
    class AppUserRow {
        public Long userId;
        public String userName;
    }
}
