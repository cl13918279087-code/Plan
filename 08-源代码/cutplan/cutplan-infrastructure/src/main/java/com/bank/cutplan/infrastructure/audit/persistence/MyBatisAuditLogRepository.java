package com.bank.cutplan.infrastructure.audit.persistence;

import com.bank.cutplan.infrastructure.support.InfrastructureJson;
import com.bank.cutplan.shared.audit.AuditEntry;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import java.util.Map;
import java.util.Objects;

/**
 * 审计日志仓储的 MyBatis 实现（T-S2-10）。
 *
 * <p>只提供写：审计表挂了触发器禁止 UPDATE/DELETE，这是它的价值所在。
 * 读审计（筛选、导出）属于管理端需求，等有入口了再加查询方法。
 */
public class MyBatisAuditLogRepository implements AuditLogRepository {

    private final AuditLogMapper mapper;

    public MyBatisAuditLogRepository(AuditLogMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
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
        row.result = entry.result();
        mapper.insert(row);
    }

    private static String writeJson(Map<String, Object> data) {
        try {
            return InfrastructureJson.mapper().writeValueAsString(data);
        } catch (Exception e) {
            throw new IllegalStateException("审计数据序列化失败", e);
        }
    }
}
