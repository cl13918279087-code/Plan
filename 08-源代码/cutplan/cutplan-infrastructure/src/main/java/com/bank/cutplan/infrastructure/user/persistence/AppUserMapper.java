package com.bank.cutplan.infrastructure.user.persistence;

import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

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

    @Select("SELECT user_id AS userId, user_name AS userName, source FROM app_user"
        + " WHERE user_id = #{userId}")
    AppUserRow findById(@Param("userId") long userId);

    /** 维护页分页：按编号升序（无排序键会让翻页结果在两次请求间漂移）。 */
    @Select("SELECT user_id AS userId, user_name AS userName, source FROM app_user"
        + " ORDER BY user_id LIMIT #{limit} OFFSET #{offset}")
    List<AppUserRow> listPage(@Param("offset") int offset, @Param("limit") int limit);

    @Select("SELECT count(*) FROM app_user")
    long countAll();

    /** 人工改名：同时把 source 置为 MANUAL，否则下一次请求头会把名字盖回去。 */
    @Update("UPDATE app_user SET user_name = #{userName}, source = 'MANUAL', updated_at = now()"
        + " WHERE user_id = #{userId}")
    int renameManual(@Param("userId") long userId, @Param("userName") String userName);

    /** 行载体：编号、姓名，可选来源。 */
    class AppUserRow {
        public Long userId;
        public String userName;
        public String source;
    }
}
