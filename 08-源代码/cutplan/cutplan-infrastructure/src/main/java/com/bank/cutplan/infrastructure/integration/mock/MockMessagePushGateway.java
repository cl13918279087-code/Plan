package com.bank.cutplan.infrastructure.integration.mock;

import com.bank.cutplan.integration.domain.model.PushMessage;
import com.bank.cutplan.integration.domain.model.PushReceipt;
import com.bank.cutplan.integration.domain.repository.MessagePushGateway;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 消息推送网关的本地 Mock（T-S5-01）。
 *
 * <p>按幂等键去重：契约测试要能证明"同一事件重试不会重复发两条"，
 * 这正是对端最重要的一个承诺，Mock 必须把它做出来而不是无脑返回成功。
 */
@Component
@ConditionalOnProperty(name = "cutplan.integration.mode", havingValue = "mock",
    matchIfMissing = true)
public class MockMessagePushGateway implements MessagePushGateway {

    private final Map<String, String> sent = new ConcurrentHashMap<>();
    private final AtomicLong seq = new AtomicLong();

    @Override
    public PushReceipt send(PushMessage message) {
        String existing = sent.get(message.idempotencyKey());
        if (existing != null) {
            return PushReceipt.accepted(existing);
        }
        String messageId = "MOCK-" + seq.incrementAndGet();
        sent.put(message.idempotencyKey(), messageId);
        return PushReceipt.accepted(messageId);
    }

    /** 测试用：实际发出（去重后）的条数。 */
    public int sentCount() {
        return sent.size();
    }
}