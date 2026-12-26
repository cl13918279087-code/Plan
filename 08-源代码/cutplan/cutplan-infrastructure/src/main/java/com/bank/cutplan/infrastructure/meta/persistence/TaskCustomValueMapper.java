package com.bank.cutplan.infrastructure.meta.persistence;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * {@code task_custom_value} 表映射（需求 4.19.3，S-18c2）。
 *
 * <p>两处只有真库才验得出的写法：
 * <ul>
 *   <li>{@code values} 是 jsonb：写入必须 {@code CAST(... AS jsonb)}，读取用 {@code values::text}
 *       （PG 不会把 varchar 隐式转 jsonb，同 {@code meta_custom_field.validation}）</li>
 *   <li>写入走 {@code ON CONFLICT (task_pk)}：本表主键就是 {@code task_pk}，
 *       先查后插在并发录入时必撞主键，冲突分支必须把 {@code values} 与 {@code updated_at} 都刷新</li>
 * </ul>
 */
@Mapper
public interface TaskCustomValueMapper {

    /** 读某任务的取值 JSON 文本；没有行返回 {@code null}。 */
    @Select("SELECT values::text FROM task_custom_value WHERE task_pk = #{taskPk}")
    String findValuesText(@Param("taskPk") long taskPk);

    /** 写入或整行覆盖（主键冲突即更新，同时刷新 {@code plan_id} 以防任务换计划后残留旧值归属）。 */
    @Insert("INSERT INTO task_custom_value (task_pk, plan_id, values, updated_at)"
        + " VALUES (#{taskPk}, #{planId}, CAST(#{values} AS jsonb), now())"
        + " ON CONFLICT (task_pk) DO UPDATE SET plan_id = EXCLUDED.plan_id,"
        + " values = EXCLUDED.values, updated_at = now()")
    int upsert(@Param("taskPk") long taskPk, @Param("planId") long planId,
               @Param("values") String values);
}