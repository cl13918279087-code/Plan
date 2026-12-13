package com.bank.cutplan.shared.audit;

import java.util.ArrayList;
import java.util.List;

/**
 * 审计仓储的内存实现（测试替身）。
 *
 * <p>把写下来的记录留着供断言：审计的价值就在「事后能查」，
 * 只写不看的实现等于没有。
 */
public class InMemoryAuditLogRepository implements AuditLogRepository {

    private final List<AuditEntry> entries = new ArrayList<>();

    @Override
    public void write(AuditEntry entry) {
        entries.add(entry);
    }

    /** 已写入的记录（测试断言用）。 */
    public List<AuditEntry> entries() {
        return List.copyOf(entries);
    }

    /** 某动作的记录数（测试断言用）。 */
    public long countOf(AuditAction action) {
        return entries.stream().filter(e -> e.action() == action).count();
    }
}
