package com.bank.cutplan.messaging.domain;

import com.bank.cutplan.messaging.domain.model.OutboxMessage;

/**
 * 出箱告警出口（T-S4-09，设计 §8.5：超过重试上限转 FAILED 并告警）。
 *
 * <p>单独抽成端口而不是直接打日志：转 FAILED 意味着消息永久没送出去，
 * 需要有人来看；接真实告警渠道时只换实现，不动投递逻辑。
 */
public interface MessageAlert {

    /**
     * 消息重试超限、进入失败终态。
     *
     * @param message 失败的消息
     * @param reason  失败原因
     */
    void failed(OutboxMessage message, String reason);
}
