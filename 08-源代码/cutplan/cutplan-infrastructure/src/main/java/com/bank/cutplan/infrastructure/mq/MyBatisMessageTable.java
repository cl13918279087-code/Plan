package com.bank.cutplan.infrastructure.mq;

import com.bank.cutplan.messaging.domain.model.OutboxMessage;
import com.bank.cutplan.messaging.domain.repository.MessageTable;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.stereotype.Repository;

/**
 * 本地消息表的 MyBatis 实现（T-S4-09，设计 §8.5）。
 */
@Repository
public class MyBatisMessageTable implements MessageTable {

    private final OutboxMapper mapper;

    public MyBatisMessageTable(OutboxMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public long enqueue(String topic, String payload) {
        OutboxMapper.OutboxRow row = new OutboxMapper.OutboxRow();
        row.topic = topic;
        row.payload = payload;
        mapper.insert(row);
        return row.id == null ? 0L : row.id;
    }

    @Override
    public List<OutboxMessage> claimPending(Instant now, int limit) {
        return mapper.claimPending(now.atOffset(ZoneOffset.UTC), limit).stream()
            .map(MyBatisMessageTable::toDomain)
            .toList();
    }

    @Override
    public int markSent(long id) {
        return mapper.markSent(id);
    }

    @Override
    public int reschedule(long id, int retryCount, Instant nextRetryAt) {
        return mapper.reschedule(id, retryCount, nextRetryAt.atOffset(ZoneOffset.UTC));
    }

    @Override
    public int markFailed(long id, int retryCount) {
        return mapper.markFailed(id, retryCount);
    }

    @Override
    public long countPending(Instant now) {
        return mapper.countPending(now.atOffset(ZoneOffset.UTC));
    }

    private static OutboxMessage toDomain(OutboxMapper.OutboxRow row) {
        return new OutboxMessage(row.id, row.topic, row.payload,
            row.retryCount == null ? 0 : row.retryCount,
            row.createdAt == null ? null : row.createdAt.toInstant());
    }
}
