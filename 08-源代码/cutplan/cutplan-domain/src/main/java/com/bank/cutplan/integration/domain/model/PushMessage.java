package com.bank.cutplan.integration.domain.model;

import java.util.List;
import java.util.Map;

/**
 * 待推送消息（T-S5-01）。
 *
 * @param channel       通道：IM / SMS / EMAIL（对端决定具体模板）
 * @param receivers     接收人工号
 * @param templateCode  对端模板编码
 * @param params        模板参数
 * @param idempotencyKey 幂等键；同一条业务事件重试必须复用
 */
public record PushMessage(Channel channel, List<String> receivers, String templateCode,
                          Map<String, String> params, String idempotencyKey) {

    public PushMessage {
        if (channel == null) {
            throw new IllegalArgumentException("channel 不能为空");
        }
        if (receivers == null || receivers.isEmpty()) {
            throw new IllegalArgumentException("receivers 不能为空");
        }
        if (templateCode == null || templateCode.isBlank()) {
            throw new IllegalArgumentException("templateCode 不能为空");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("idempotencyKey 不能为空");
        }
        receivers = List.copyOf(receivers);
        params = params == null ? Map.of() : Map.copyOf(params);
    }

    /** 推送通道。 */
    public enum Channel {
        /** 企业 IM。 */
        IM,
        /** 短信。 */
        SMS,
        /** 邮件。 */
        EMAIL
    }
}