package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.plan.domain.repository.PlanListRepository.PlanSummary;
import java.sql.Timestamp;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 计划列表读取（D-13）。
 *
 * <p>与 {@link PlanMapper} 分开：那个是「按主键取一行」，这个是「按成员分页取多行」，
 * 两者索引与排序都不同，混在一起以后谁都不敢改。
 *
 * <p>成员过滤放在 SQL 里而不是取出来再筛：先查全表再在内存里过滤，等于把不该看的
 * 计划先读进了 JVM，日志、堆转储、异常信息都可能带出去。
 */
@Mapper
public interface PlanListMapper {

    /** 该成员参与的计划，按割接窗口倒序（最近要做的排前面）。 */
    @Select("SELECT p.id AS id, p.plan_code AS planCode, p.plan_name AS planName,"
        + " p.batch_no AS batchNo, p.cutover_start AS cutoverStart,"
        + " p.cutover_finish AS cutoverFinish, p.status AS status, pm.role AS role"
        + " FROM plan p JOIN plan_member pm ON pm.plan_id = p.id"
        + " WHERE pm.user_id = #{userId} AND p.deleted_at IS NULL"
        + " ORDER BY p.cutover_start DESC, p.id DESC"
        + " LIMIT #{limit} OFFSET #{offset}")
    List<Row> findByMember(@Param("userId") long userId,
                           @Param("offset") int offset,
                           @Param("limit") int limit);

    /** 与列表同口径的总数，供分页器显示总页数。 */
    @Select("SELECT count(*) FROM plan p JOIN plan_member pm ON pm.plan_id = p.id"
        + " WHERE pm.user_id = #{userId} AND p.deleted_at IS NULL")
    long countByMember(@Param("userId") long userId);

    /** 扁平行载体。 */
    class Row {
        public Long id;
        public String planCode;
        public String planName;
        public String batchNo;
        public Timestamp cutoverStart;
        public Timestamp cutoverFinish;
        public String status;
        public String role;

        public PlanSummary toSummary() {
            return new PlanSummary(id, planCode, planName, batchNo,
                cutoverStart == null ? null : cutoverStart.toInstant(),
                cutoverFinish == null ? null : cutoverFinish.toInstant(),
                status, role);
        }
    }
}
