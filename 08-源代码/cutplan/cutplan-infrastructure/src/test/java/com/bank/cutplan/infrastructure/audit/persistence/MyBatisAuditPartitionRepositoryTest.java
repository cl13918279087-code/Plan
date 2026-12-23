package com.bank.cutplan.infrastructure.audit.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.YearMonth;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 审计分区维护（T-S4-07）。
 *
 * <p>盯住两点：传给数据库函数的日期必须是当月 1 号（分区按月起，
 * 传月中哪天都能建档但会落到按月命名之外的分区名上）；数据库返回 null 时按「没建」处理，
 * 不能拆箱成 NPE 把审计写入链路一起带崩。
 */
class MyBatisAuditPartitionRepositoryTest {

    @Test
    @DisplayName("建分区：日期按下月首日传入，返回 true")
    void ensurePartitionPassesFirstDayOfMonth() {
        LocalDate[] captured = new LocalDate[1];
        MyBatisAuditPartitionRepository repository = new MyBatisAuditPartitionRepository(month -> {
            captured[0] = month;
            return Boolean.TRUE;
        });

        assertThat(repository.ensurePartition(YearMonth.of(2027, 2))).isTrue();
        assertThat(captured[0]).isEqualTo(LocalDate.of(2027, 2, 1));
    }

    @Test
    @DisplayName("数据库返回 false → 没建（已存在）")
    void falseMeansNotCreated() {
        MyBatisAuditPartitionRepository repository =
            new MyBatisAuditPartitionRepository(month -> Boolean.FALSE);

        assertThat(repository.ensurePartition(YearMonth.of(2026, 12))).isFalse();
    }

    @Test
    @DisplayName("数据库函数返回 null（无返回值）→ 按没建处理，不抛 NPE")
    void nullMeansNotCreated() {
        MyBatisAuditPartitionRepository repository =
            new MyBatisAuditPartitionRepository(month -> null);

        assertThat(repository.ensurePartition(YearMonth.of(2026, 12))).isFalse();
    }
}
