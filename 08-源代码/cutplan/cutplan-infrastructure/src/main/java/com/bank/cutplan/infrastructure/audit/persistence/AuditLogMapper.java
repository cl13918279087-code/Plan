package com.bank.cutplan.infrastructure.audit.persistence;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Select;

/**
 * 审计日志写入（T-S2-10 / T-S4-07）。
 *
 * <p>{@code before_data}/{@code after_data} 是 jsonb 列，直接塞字符串会被 PG
 * 拒（类型是 jsonb 而非 text），所以显式 CAST。
 *
 * <p>审计表按 {@code created_at} 做范围分区，写入时用数据库默认的 now()，
 * 由 PG 路由到当期分区；分区表没有默认分区，跨月时若没有对应分区会直接报错——
 * 这是刻意的：宁可写失败让人补分区，也不要把审计记录悄悄丢掉。
 * 补分区由 {@code ensure_audit_partition()} 函数与 {@code AuditPartitionJob} 负责。
 *
 * <p>{@code operator_ip} 是 inet 列：非法 IP 会被 PG 拒绝，写入前必须清洗
 * （见 {@code HttpAuditContext}）；类型也要显式 CAST，PG 不做 varchar→inet 的隐式转换。
 */
@Mapper
public interface AuditLogMapper {

    @Insert("INSERT INTO audit_log (plan_id, module, action, target_type, target_id,"
        + " before_data, after_data, operator_id, operator_ip, trace_id, result)"
        + " VALUES (#{row.planId}, #{row.module}, #{row.action}, #{row.targetType},"
        + " #{row.targetId}, CAST(#{row.beforeData} AS jsonb),"
        + " CAST(#{row.afterData} AS jsonb), #{row.operatorId},"
        + " CAST(#{row.operatorIp} AS inet), #{row.traceId}, #{row.result})")
    int insert(@Param("row") AuditRow row);

    /**
     * 最近一次「改了某字段」的成功审计的操作人（S-08e）。
     *
     * <p>用 jsonb 的键存在判断 {@code jsonb_exists} 而不是 LIKE：后者会把值里出现同名字串的记录也算进来。
     * 不能写 {@code after_data ? #{field}}——字面 {@code ?} 会被 MyBatis 当成第 5 个 JDBC 占位符，
     * 运行时抛「No value specified for parameter 5」，检查器接口在真库下必崩（S-08f 发现）。
     * 排序先按 {@code created_at} 再按 {@code id}：同一事务里两条同刻记录，取后写的那条。
     */
    @Select("SELECT operator_id FROM audit_log"
        + " WHERE plan_id = #{planId} AND target_type = #{targetType}"
        + " AND target_id = #{targetId} AND result = 'SUCCESS'"
        + " AND jsonb_exists(after_data, #{field})"
        + " ORDER BY created_at DESC, id DESC LIMIT 1")
    Long selectLatestOperator(@Param("planId") Long planId, @Param("targetType") String targetType,
                              @Param("targetId") String targetId, @Param("field") String field);



    /** 审计行载体。 */
    class AuditRow {
        public Long planId;
        public String module;
        public String action;
        public String targetType;
        public String targetId;
        public String beforeData;
        public String afterData;
        public Long operatorId;
        public String operatorIp;
        public String traceId;
        public String result;
    }
}
