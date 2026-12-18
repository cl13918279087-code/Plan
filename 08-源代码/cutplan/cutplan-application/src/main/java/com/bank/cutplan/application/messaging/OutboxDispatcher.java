package com.bank.cutplan.application.messaging;

import com.bank.cutplan.messaging.domain.MessageAlert;
import com.bank.cutplan.messaging.domain.MessageHandler;
import com.bank.cutplan.messaging.domain.OutboxBackoff;
import com.bank.cutplan.messaging.domain.model.OutboxMessage;
import com.bank.cutplan.messaging.domain.repository.MessageTable;
import com.bank.cutplan.shared.ClockSupport;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.annotation.Transactional;

/**
 * 出箱投递（T-S4-09，设计 §8.5）。
 *
 * <p>取批、投递、回写状态放在同一个事务里：{@code FOR UPDATE SKIP LOCKED} 拿到的行锁
 * 一直持有到事务结束，另一个实例在同一时刻扫到同一批时会直接跳过被锁的行，
 * 这正是「两实例消费不重复」的保证（设计 §8.8 并发场景验证矩阵）。
 *
 * <p>为什么不拆成「先认领再投递」两段事务：认领需要一个中间状态（如 PROCESSING），
 * 而认领事务提交后、投递完成前进程崩溃，消息会卡在中间状态无人认领，
 * 还得再加一套超时捞回的逻辑。当前投递方都是进程内短操作，一次事务更简单也更安全。
 * 将来接入长耗时的外部调用时，再改成认领模式并补上超时捞回。
 *
 * <p>投递失败不抛异常：失败要落到「改期重试」的状态更新上，
 * 若把异常抛出去让整个事务回滚，重试次数与下次重试时间就一起丢了。
 */
// 不能标 final：Spring 用 CGLIB 生成子类做代理（事务/审计切面），final 会让启动失败。
// 构造器校验抛异常的 CT_CONSTRUCTOR_THROW 在排除清单里单独说明。
public class OutboxDispatcher {

    private final MessageTable messageTable;
    private final Map<String, MessageHandler> handlers;
    private final int maxRetry;
    private final MessageAlert alert;

    public OutboxDispatcher(MessageTable messageTable, List<MessageHandler> handlerList,
                            int maxRetry, MessageAlert alert) {
        this.messageTable = messageTable;
        this.maxRetry = maxRetry;
        this.alert = alert;
        this.handlers = indexByTopic(handlerList);
    }

    /**
     * 处理一批待投递消息。
     *
     * @param batchSize 单批上限
     * @return 本批处理结果
     */
    @Transactional
    public DispatchReport dispatchBatch(int batchSize) {
        Instant now = ClockSupport.instant();
        List<OutboxMessage> batch = messageTable.claimPending(now, batchSize);
        int sent = 0;
        int rescheduled = 0;
        int failed = 0;
        for (OutboxMessage message : batch) {
            MessageHandler handler = handlers.get(message.topic());
            if (handler == null) {
                // 没人接这个主题：与投递失败同等处理，靠退避最终转 FAILED 并告警，
                // 这样「配错了 topic」不会变成一条永远躺在表里的僵尸消息
                if (handleFailure(message, now, "没有注册处理器: " + message.topic())) {
                    failed++;
                } else {
                    rescheduled++;
                }
                continue;
            }
            try {
                handler.handle(message);
                messageTable.markSent(message.id());
                sent++;
            } catch (RuntimeException ex) {
                if (handleFailure(message, now, describe(ex))) {
                    failed++;
                } else {
                    rescheduled++;
                }
            }
        }
        return new DispatchReport(batch.size(), sent, rescheduled, failed);
    }

    /**
     * 失败处理：未超限就改期重试，超限就转失败终态并告警。
     *
     * @return true 表示已转失败终态，false 表示只是改期重试
     */
    private boolean handleFailure(OutboxMessage message, Instant now, String reason) {
        int retryCount = message.retryCount() + 1;
        if (retryCount > maxRetry) {
            messageTable.markFailed(message.id(), retryCount);
            alert.failed(message, reason);
            return true;
        }
        Instant nextRetryAt = now.plus(OutboxBackoff.delayFor(retryCount));
        messageTable.reschedule(message.id(), retryCount, nextRetryAt);
        return false;
    }

    private static String describe(RuntimeException ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }

    /**
     * 按主题索引处理器。
     *
     * <p>主题重复时直接启动失败：两个处理器抢同一个主题，
     * 消息会随机落到其中一个手里，行为不可预期；这属于配置错误，要尽早暴露。
     */
    private static Map<String, MessageHandler> indexByTopic(List<MessageHandler> handlerList) {
        Map<String, MessageHandler> map = new HashMap<>();
        for (MessageHandler handler : handlerList) {
            MessageHandler previous = map.put(handler.topic(), handler);
            if (previous != null) {
                throw new IllegalStateException("主题重复注册: " + handler.topic());
            }
        }
        return map;
    }

    /**
     * 一批消息的处理结果。
     *
     * @param claimed     认领到的条数
     * @param sent        投递成功条数
     * @param rescheduled 改期重试条数
     * @param failed      转失败终态条数
     */
    public record DispatchReport(int claimed, int sent, int rescheduled, int failed) {
    }
}
