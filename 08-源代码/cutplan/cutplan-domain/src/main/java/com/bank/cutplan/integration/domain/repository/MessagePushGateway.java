package com.bank.cutplan.integration.domain.repository;

import com.bank.cutplan.integration.domain.model.PushMessage;
import com.bank.cutplan.integration.domain.model.PushReceipt;

/**
 * 消息推送防腐层端口（T-S5-01）。
 *
 * <p>只做"发出去并拿到受理回执"，不做模板管理、不做重发调度：
 * 重发由本系统的重试策略驱动（带幂等键），把重发交给对端会和我们的退避策略打架。
 */
public interface MessagePushGateway {

    /** 推送一条消息；对端不可用或拒绝受理时抛 {@code E10006}。 */
    PushReceipt send(PushMessage message);
}