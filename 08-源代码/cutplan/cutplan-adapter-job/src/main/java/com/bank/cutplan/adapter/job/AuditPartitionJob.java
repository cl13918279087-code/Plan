package com.bank.cutplan.adapter.job;

import com.bank.cutplan.shared.audit.AuditPartitionRepository;
import java.time.YearMonth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 审计分区维护任务（T-S4-07）。
 *
 * <p>每天跑一次而不是每月一次：分区缺失的代价是「审计写不进去 → 业务事务回滚」，
 * 等到月初才发现就晚了。函数是幂等的，重复调用不会报错，多实例部署也安全。
 *
 * <p>建的是往后三个月的分区：留出余量，避免月初那次执行因机器停机而漏掉。
 */
@Component
public class AuditPartitionJob {

    private static final Logger log = LoggerFactory.getLogger(AuditPartitionJob.class);

    /** 一次建几个月的分区。 */
    private static final int MONTHS_AHEAD = 3;

    private final AuditPartitionRepository partitionRepository;

    public AuditPartitionJob(AuditPartitionRepository partitionRepository) {
        this.partitionRepository = partitionRepository;
    }

    /** 补齐未来几个月的审计分区。 */
    @Scheduled(cron = "${cutplan.audit.partition-cron:0 10 2 * * *}", zone = "Asia/Shanghai")
    public void ensurePartitions() {
        YearMonth start = YearMonth.now().plusMonths(1);
        int created = 0;
        for (int i = 0; i < MONTHS_AHEAD; i++) {
            if (partitionRepository.ensurePartition(start.plusMonths(i))) {
                created++;
            }
        }
        if (created > 0) {
            log.info("已补建审计分区 {} 个，起始月份 {}", created, start);
        }
    }
}
