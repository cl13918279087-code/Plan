package com.bank.cutplan.messaging.domain;

import com.bank.cutplan.messaging.domain.model.OutboxMessage;

/**
 * 消息投递器（T-S4-09）。
 *
 * <p>一个实现只负责一个主题：出箱按主题路由，找不到处理器的消息只能退避重试，
 * 等价于「消息还没人接」。
 *
 * <p>投递失败要抛异常，不要自己吞掉——退避与重试次数由出箱统一算，
 * 各处理器的重试策略不一致是线上问题排查最费时间的来源。
 */
public interface MessageHandler {

    /** 本处理器负责的主题。 */
    String topic();

    /**
     * 投递消息。
     *
     * @param message 待投递消息
     * @throws RuntimeException 投递失败，出箱会按退避策略重试
     */
    void handle(OutboxMessage message);
}
