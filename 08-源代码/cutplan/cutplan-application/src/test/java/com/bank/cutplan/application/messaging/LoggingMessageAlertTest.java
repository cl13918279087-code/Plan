package com.bank.cutplan.application.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.bank.cutplan.messaging.domain.MessageHandler;
import com.bank.cutplan.messaging.domain.model.OutboxMessage;
import com.bank.cutplan.messaging.domain.repository.InMemoryMessageTable;
import com.bank.cutplan.shared.ClockSupport;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 默认告警实现（T-S4-09，切片 43）。
 *
 * <p>告警本身只是写一行 ERROR 日志，但它挂在出箱的失败终态之后、同一个事务里
 * （{@code OutboxDispatcher#handleFailure} 先 {@code markFailed} 再 {@code alert.failed}）。
 * 所以真正的风险不是「日志写得好不好看」，而是<b>告警实现一抛异常，整个事务回滚，
 * 已转 FAILED 的消息会被退回 PENDING 无限重投</b>，且没人收到告警。
 * 断言就落在这条：告警必须永不抛出。
 */
class LoggingMessageAlertTest {

    private static final String TOPIC = "CHANGESET_APPLIED";
    private static final Instant NOW = Instant.parse("2026-12-14T02:00:00Z");

    @BeforeEach
    void setUp() {
        ClockSupport.install(Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void tearDown() {
        // 复位成系统时钟：固定时钟泄漏到其他用例会让「未到期的消息被认领」这类断言假绿
        ClockSupport.install(Clock.systemUTC());
    }

    @Test
    @DisplayName("告警不抛异常：重试超限转 FAILED 后事务不被回滚，消息不会重回 PENDING")
    void alertDoesNotBreakFailedTransition() {
        InMemoryMessageTable table = new InMemoryMessageTable();
        long id = table.enqueue(TOPIC, "{\"id\":1}");
        MessageHandler alwaysFails = new MessageHandler() {
            @Override
            public String topic() {
                return TOPIC;
            }

            @Override
            public void handle(OutboxMessage message) {
                throw new IllegalStateException("下游拒绝");
            }
        };
        // maxRetry = 0：第一次失败即达上限，直接走「终态 + 告警」这条路
        OutboxDispatcher dispatcher = new OutboxDispatcher(table, List.of(alwaysFails), 0,
            new LoggingMessageAlert());

        // 若告警抛异常，dispatchBatch 会把异常抛给调用方、事务回滚——这一步就红了
        OutboxDispatcher.DispatchReport report = dispatcher.dispatchBatch(10);

        assertThat(report.claimed()).isEqualTo(1);
        assertThat(report.failed()).isEqualTo(1);
        assertThat(table.statusOf(id)).isEqualTo("FAILED");
        assertThat(table.retryCountOf(id)).isEqualTo(1);
    }

    @Test
    @DisplayName("直接调用 failed 也不抛：字段缺失（无原因）时只降级文案")
    void failedToleratesMissingReason() {
        LoggingMessageAlert alert = new LoggingMessageAlert();
        OutboxMessage message = new OutboxMessage(7L, TOPIC, "{}", 3, NOW);

        assertThatCode(() -> alert.failed(message, null)).doesNotThrowAnyException();
    }
}
