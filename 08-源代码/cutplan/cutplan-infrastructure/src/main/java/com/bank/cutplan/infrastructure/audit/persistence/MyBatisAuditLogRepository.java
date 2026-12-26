package com.bank.cutplan.infrastructure.audit.persistence;

import com.bank.cutplan.infrastructure.support.InfrastructureJson;
import com.bank.cutplan.shared.audit.AuditContext;
import com.bank.cutplan.shared.audit.AuditEntry;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import java.util.Map;
import java.util.Optional;
import java.util.Optional;
import java.util.Objects;

/**
 * 审计日志仓储的 MyBatis 实现（T-S2-10 / T-S4-07）。
 *
 * <p>只提供写：审计表挂了触发器禁止 UPDATE/DELETE，这是它的价值所在。
 * 读审计（筛选、导出）属于管理端需求，等有入口了再加查询方法。
 *
 * <p>{@code trace_id} 与 {@code operator_ip} 由 {@link AuditContext} 补齐：
 * 这两个值属于「这条记录是在什么环境下产生的」，业务代码拿不到，
 * 硬塞进用例参数只会让每个方法多两个无用参数。
 */
public class MyBatisAuditLogRepository implements AuditLogRepository {

    /** 无上下文的实现：定时任务等非 HTTP 线程用。 */
    private static final AuditContext EMPTY_CONTEXT = new AuditContext() {
        @Override
        public String traceId() {
            return null;
        }

        @Override
        public String operatorIp() {
            return null;
        }
    };

    private final AuditLogMapper mapper;
    private final AuditContext auditContext;

    public MyBatisAuditLogRepository(AuditLogMapper mapper) {
        this(mapper, EMPTY_CONTEXT);
    }

    public MyBatisAuditLogRepository(AuditLogMapper mapper, AuditContext auditContext) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.auditContext = auditContext == null ? EMPTY_CONTEXT : auditContext;
    }

    @Override
    public void write(AuditEntry entry) {
        Objects.requireNonNull(entry, "entry");
        AuditLogMapper.AuditRow row = new AuditLogMapper.AuditRow();
        row.planId = entry.planId();
        row.module = entry.action().module();
        row.action = entry.action().action();
        row.targetType = entry.targetType();
        row.targetId = entry.targetId();
        row.beforeData = writeJson(entry.beforeData());
        row.afterData = writeJson(entry.afterData());
        row.operatorId = entry.operatorId();
        row.operatorIp = auditContext.operatorIp();
        row.traceId = auditContext.traceId();
        row.result = entry.result();
        mapper.insert(row);
    }

    @Override
    public Optional<Long> latestOperator(Long planId, String targetType, String targetId,
                                         String field) {
        return Optional.ofNullable(mapper.selectLatestOperator(planId, targetType, targetId, field));
    }



    private static String writeJson(Map<String, Object> data) {
        try {
            return InfrastructureJson.mapper().writeValueAsString(data);
        } catch (Exception e) {
            throw new IllegalStateException("审计数据序列化失败", e);
        }
    }
}
