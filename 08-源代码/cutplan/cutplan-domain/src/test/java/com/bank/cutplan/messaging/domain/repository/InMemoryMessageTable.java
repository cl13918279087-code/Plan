package com.bank.cutplan.messaging.domain.repository;

import com.bank.cutplan.messaging.domain.model.OutboxMessage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内存版本地消息表（测试替身，供应用层与定时任务层用例使用）。
 *
 * <p>不模拟数据库的行锁：SKIP LOCKED 的「两实例不重复」只有真库能验，
 * 这条留给集成测试；这里只保证状态流转语义与真库一致。
 */
public class InMemoryMessageTable implements MessageTable {

    private final Map<Long, Row> rows = new LinkedHashMap<>();
    private long seq;

    @Override
    public long enqueue(String topic, String payload) {
        long id = ++seq;
        // 入队即可投递：nextRetryAt 取纪元，保证任何时刻的扫描都能取到
        rows.put(id, new Row(id, topic, payload, 0, Instant.EPOCH, Instant.EPOCH, "PENDING"));
        return id;
    }

    @Override
    public List<OutboxMessage> claimPending(Instant now, int limit) {
        List<OutboxMessage> claimed = new ArrayList<>();
        for (Row row : rows.values()) {
            if (claimed.size() >= limit) {
                break;
            }
            if ("PENDING".equals(row.status) && !row.nextRetryAt.isAfter(now)) {
                claimed.add(new OutboxMessage(row.id, row.topic, row.payload, row.retryCount,
                    row.createdAt));
            }
        }
        return claimed;
    }

    @Override
    public int markSent(long id) {
        Row row = rows.get(id);
        if (row == null || !"PENDING".equals(row.status)) {
            return 0;
        }
        row.status = "SENT";
        return 1;
    }

    @Override
    public int reschedule(long id, int retryCount, Instant nextRetryAt) {
        Row row = rows.get(id);
        if (row == null || !"PENDING".equals(row.status)) {
            return 0;
        }
        row.retryCount = retryCount;
        row.nextRetryAt = nextRetryAt;
        return 1;
    }

    @Override
    public int markFailed(long id, int retryCount) {
        Row row = rows.get(id);
        if (row == null || !"PENDING".equals(row.status)) {
            return 0;
        }
        row.status = "FAILED";
        row.retryCount = retryCount;
        return 1;
    }

    @Override
    public long countPending(Instant now) {
        return rows.values().stream()
            .filter(row -> "PENDING".equals(row.status) && !row.nextRetryAt.isAfter(now))
            .count();
    }

    /** 消息当前状态（测试断言用）。 */
    public String statusOf(long id) {
        Row row = rows.get(id);
        return row == null ? null : row.status;
    }

    /** 消息当前重试次数（测试断言用）。 */
    public int retryCountOf(long id) {
        Row row = rows.get(id);
        return row == null ? -1 : row.retryCount;
    }

    /** 消息下次重试时间（测试断言用）。 */
    public Instant nextRetryAtOf(long id) {
        Row row = rows.get(id);
        return row == null ? null : row.nextRetryAt;
    }

    /** 消息总数（测试断言用）。 */
    public int size() {
        return rows.size();
    }

    /** 表内一行的可变状态。 */
    private static final class Row {
        private final long id;
        private final String topic;
        private final String payload;
        private final Instant createdAt;
        private int retryCount;
        private Instant nextRetryAt;
        private String status;

        private Row(long id, String topic, String payload, int retryCount, Instant nextRetryAt,
                    Instant createdAt, String status) {
            this.id = id;
            this.topic = topic;
            this.payload = payload;
            this.retryCount = retryCount;
            this.nextRetryAt = nextRetryAt;
            this.createdAt = createdAt;
            this.status = status;
        }
    }
}
