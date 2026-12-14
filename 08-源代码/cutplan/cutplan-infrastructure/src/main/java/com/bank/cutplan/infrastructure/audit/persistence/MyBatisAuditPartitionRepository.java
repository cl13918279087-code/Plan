package com.bank.cutplan.infrastructure.audit.persistence;

import com.bank.cutplan.shared.audit.AuditPartitionRepository;
import java.time.LocalDate;
import java.time.YearMonth;
import org.springframework.stereotype.Repository;

/**
 * 审计分区维护的 MyBatis 实现（T-S4-07）。
 */
@Repository
public class MyBatisAuditPartitionRepository implements AuditPartitionRepository {

    private final AuditPartitionMapper mapper;

    public MyBatisAuditPartitionRepository(AuditPartitionMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public boolean ensurePartition(YearMonth month) {
        Boolean created = mapper.ensurePartition(LocalDate.of(month.getYear(), month.getMonthValue(), 1));
        return Boolean.TRUE.equals(created);
    }
}
