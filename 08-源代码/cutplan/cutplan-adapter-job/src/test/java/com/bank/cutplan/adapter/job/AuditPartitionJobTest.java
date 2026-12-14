package com.bank.cutplan.adapter.job;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.shared.audit.AuditPartitionRepository;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 审计分区维护任务（T-S4-07）。
 *
 * <p>盯住「建的是往后几个月」：只建下个月的话，机器停机一次就又断档了，
 * 而分区一断，审计写入整体失败，业务跟着回滚。
 */
class AuditPartitionJobTest {

    @Test
    @DisplayName("一次补齐三个月的分区")
    void ensuresNextThreeMonths() {
        RecordingRepository repository = new RecordingRepository();
        AuditPartitionJob job = new AuditPartitionJob(repository);

        job.ensurePartitions();

        YearMonth expectedStart = YearMonth.now().plusMonths(1);
        assertThat(repository.requested).containsExactly(
            expectedStart, expectedStart.plusMonths(1), expectedStart.plusMonths(2));
    }

    @Test
    @DisplayName("已存在的分区不会被重复创建")
    void existingPartitionIsSkipped() {
        RecordingRepository repository = new RecordingRepository();
        repository.existing = true;
        AuditPartitionJob job = new AuditPartitionJob(repository);

        job.ensurePartitions();

        assertThat(repository.created).isZero();
        assertThat(repository.requested).hasSize(3);
    }

    /** 记录被请求的月份。 */
    private static final class RecordingRepository implements AuditPartitionRepository {

        private final List<YearMonth> requested = new ArrayList<>();
        private boolean existing;
        private int created;

        @Override
        public boolean ensurePartition(YearMonth month) {
            requested.add(month);
            if (existing) {
                return false;
            }
            created++;
            return true;
        }
    }
}
