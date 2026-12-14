package com.bank.cutplan.application.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
 * 出箱投递（T-S4-09）。
 *
 * <p>重点是三件事：投成功就置 SENT；投失败按阶梯退避改期；
 * 重试次数超限才转 FAILED 并告警——顺序反了会出现「失败的消息被标记成已发送」。
 */
class OutboxDispatcherTest {

    private static final String TOPIC = "CHANGESET_APPLIED";
    private static final Instant NOW = Instant.parse("2026-12-14T02:00:00Z");

    private InMemoryMessageTable table;
    private RecordingAlert alert;

    @BeforeEach
    void setUp() {
        ClockSupport.install(Clock.fixed(NOW, ZoneOffset.UTC));
        table = new InMemoryMessageTable();
        alert = new RecordingAlert();
    }

    @Test
    @DisplayName("没有待投消息时不做任何事")
    void emptyBatchDoesNothing() {
        OutboxDispatcher dispatcher = dispatcher(new RecordingHandler(TOPIC, false));

        OutboxDispatcher.DispatchReport report = dispatcher.dispatchBatch(10);

        assertThat(report.claimed()).isZero();
        assertThat(report.sent()).isZero();
        assertThat(report.failed()).isZero();
    }

    @Test
    @DisplayName("投递成功：消息置为 SENT")
    void successMarksSent() {
        long id = table.enqueue(TOPIC, "{\"id\":1}");
        OutboxDispatcher dispatcher = dispatcher(new RecordingHandler(TOPIC, false));

        OutboxDispatcher.DispatchReport report = dispatcher.dispatchBatch(10);

        assertThat(report.claimed()).isEqualTo(1);
        assertThat(report.sent()).isEqualTo(1);
        assertThat(table.statusOf(id)).isEqualTo("SENT");
        assertThat(alert.messages).isEmpty();
    }

    @Test
    @DisplayName("投递失败未超限：按第一级退避改期 1 秒，不转终态")
    void failureReschedulesWithFirstBackoff() {
        long id = table.enqueue(TOPIC, "{\"id\":1}");
        OutboxDispatcher dispatcher = dispatcher(new RecordingHandler(TOPIC, true));

        OutboxDispatcher.DispatchReport report = dispatcher.dispatchBatch(10);

        assertThat(report.rescheduled()).isEqualTo(1);
        assertThat(report.failed()).isZero();
        assertThat(table.statusOf(id)).isEqualTo("PENDING");
        assertThat(table.retryCountOf(id)).isEqualTo(1);
        assertThat(table.nextRetryAtOf(id)).isEqualTo(NOW.plusSeconds(1));
    }

    @Test
    @DisplayName("重试次数超限：转 FAILED 并告警")
    void retryExhaustedMarksFailedAndAlerts() {
        long id = table.enqueue(TOPIC, "{\"id\":1}");
        OutboxDispatcher dispatcher = dispatcher(new RecordingHandler(TOPIC, true), 1);

        dispatcher.dispatchBatch(10);

        // 第 1 次失败：1 > maxRetry(1) 不成立 → 改期
        assertThat(table.statusOf(id)).isEqualTo("PENDING");
        // 第 2 次失败：2 > 1 成立 → 转终态
        // 固定时钟必须往前推：改期后的消息未到期时根本不会被认领，
        // 第二轮会空跑，测试就变成在验证「什么都没发生」
        advanceClock();
        dispatcher.dispatchBatch(10);

        assertThat(table.statusOf(id)).isEqualTo("FAILED");
        assertThat(table.retryCountOf(id)).isEqualTo(2);
        assertThat(alert.messages).hasSize(1);
        assertThat(alert.messages.get(0).id()).isEqualTo(id);
    }

    @Test
    @DisplayName("没有注册处理器的主题：先改期重试，最终转 FAILED，不做僵尸消息")
    void unknownTopicEventuallyFails() {
        long id = table.enqueue("NOBODY_HANDLES_THIS", "{}");
        OutboxDispatcher dispatcher = dispatcher(new RecordingHandler(TOPIC, true), 1);

        dispatcher.dispatchBatch(10);
        assertThat(table.statusOf(id)).isEqualTo("PENDING");

        advanceClock();
        dispatcher.dispatchBatch(10);
        assertThat(table.statusOf(id)).isEqualTo("FAILED");
        assertThat(alert.messages).hasSize(1);
        assertThat(alert.reasons.get(0)).contains("没有注册处理器");
    }

    @Test
    @DisplayName("同一主题注册两个处理器时启动失败")
    void duplicateTopicRejected() {
        List<MessageHandler> handlers = List.of(new RecordingHandler(TOPIC, false),
            new RecordingHandler(TOPIC, false));

        assertThatThrownBy(() -> new OutboxDispatcher(table, handlers, 10, alert))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(TOPIC);
    }

    @Test
    @DisplayName("失败原因取异常信息，异常无消息时取类名")
    void failureReasonFallsBackToTypeName() {
        table.enqueue(TOPIC, "{}");
        MessageHandler silent = new MessageHandler() {
            @Override
            public String topic() {
                return TOPIC;
            }

            @Override
            public void handle(OutboxMessage message) {
                throw new IllegalStateException();
            }
        };
        OutboxDispatcher dispatcher = new OutboxDispatcher(table, List.of(silent), 1, alert);

        dispatcher.dispatchBatch(10);
        advanceClock();
        dispatcher.dispatchBatch(10);

        assertThat(alert.messages).hasSize(1);
        assertThat(alert.reasons.get(0)).isEqualTo("IllegalStateException");
    }

    /** 把固定时钟往前推一段，保证改期后的消息到期可被认领。 */
    private void advanceClock() {
        ClockSupport.install(Clock.fixed(NOW.plusSeconds(60), ZoneOffset.UTC));
    }

    private OutboxDispatcher dispatcher(MessageHandler handler) {
        return dispatcher(handler, 10);
    }

    private OutboxDispatcher dispatcher(MessageHandler handler, int maxRetry) {
        return new OutboxDispatcher(table, List.of(handler), maxRetry, alert);
    }

    /** 会按需抛异常的处理器。 */
    private static final class RecordingHandler implements MessageHandler {

        private final String topic;
        private final boolean fail;
        private final List<Long> received = new ArrayList<>();

        private RecordingHandler(String topic, boolean fail) {
            this.topic = topic;
            this.fail = fail;
        }

        @Override
        public String topic() {
            return topic;
        }

        @Override
        public void handle(OutboxMessage message) {
            received.add(message.id());
            if (fail) {
                throw new IllegalStateException("下游不可用");
            }
        }
    }

    /** 记录告警的出口。 */
    private static final class RecordingAlert implements MessageAlert {

        private final List<OutboxMessage> messages = new ArrayList<>();
        private final List<String> reasons = new ArrayList<>();

        @Override
        public void failed(OutboxMessage message, String reason) {
            messages.add(message);
            reasons.add(reason);
        }
    }
}
