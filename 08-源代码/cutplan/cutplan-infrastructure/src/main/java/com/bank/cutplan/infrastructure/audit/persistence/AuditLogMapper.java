package com.bank.cutplan.infrastructure.audit.persistence;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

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
