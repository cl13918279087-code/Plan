package com.bank.cutplan.adapter.job;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.application.messaging.OutboxDispatcher;
import com.bank.cutplan.messaging.domain.MessageAlert;
import com.bank.cutplan.messaging.domain.MessageHandler;
import com.bank.cutplan.messaging.domain.model.OutboxMessage;
import com.bank.cutplan.messaging.domain.repository.InMemoryMessageTable;
import com.bank.cutplan.shared.ClockSupport;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 出箱定时任务（T-S4-09）。
 *
 * <p>用真实的出箱投递器 + 内存消息表搭起来跑，不 Mock：
 * 这个任务的价值全在「定时触发 → 认领 → 投递 → 回写状态」这条链路是否接通，
 * Mock 掉中间环节等于什么都没验。
 */
class CompensateJobTest {

    private static final String TOPIC = "CHANGESET_APPLIED";

    private InMemoryMessageTable table;
    private RecordingHandler handler;

    @BeforeEach
    void setUp() {
        ClockSupport.install(Clock.fixed(Instant.parse("2026-12-14T02:00:00Z"), ZoneOffset.UTC));
        table = new InMemoryMessageTable();
        handler = new RecordingHandler();
    }

    @Test
    @DisplayName("触发一次就把待投消息送出去并标记已发送")
    void dispatchSendsPendingMessages() {
        long id = table.enqueue(TOPIC, "{\"n\":1}");
        CompensateJob job = job(50);

        job.dispatchOutbox();

        assertThat(handler.received).containsExactly(id);
        assertThat(table.statusOf(id)).isEqualTo("SENT");
    }

    @Test
    @DisplayName("批量上限生效：超出上限的消息留在表里等下一轮")
    void batchSizeLimitsOneRound() {
        table.enqueue(TOPIC, "{\"n\":1}");
        table.enqueue(TOPIC, "{\"n\":2}");
        table.enqueue(TOPIC, "{\"n\":3}");
        CompensateJob job = job(2);

        job.dispatchOutbox();

        assertThat(handler.received).hasSize(2);
        assertThat(table.countPending(Instant.parse("2026-12-14T02:00:00Z"))).isEqualTo(1);
    }

    private CompensateJob job(int batchSize) {
        OutboxDispatcher dispatcher = new OutboxDispatcher(table, List.of(handler), 10,
            new SilentAlert());
        return new CompensateJob(dispatcher, batchSize);
    }

    /** 记录收到哪些消息的处理器。 */
    private static final class RecordingHandler implements MessageHandler {

        private final List<Long> received = new ArrayList<>();

        @Override
        public String topic() {
            return TOPIC;
        }

        @Override
        public void handle(OutboxMessage message) {
            received.add(message.id());
        }
    }

    /** 不做任何事的告警出口。 */
    private static final class SilentAlert implements MessageAlert {

        @Override
        public void failed(OutboxMessage message, String reason) {
            // 测试里不关心告警内容
        }
    }
}
