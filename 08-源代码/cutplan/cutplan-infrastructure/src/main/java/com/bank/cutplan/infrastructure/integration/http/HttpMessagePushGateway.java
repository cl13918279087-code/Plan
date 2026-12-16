package com.bank.cutplan.infrastructure.integration.http;

import com.bank.cutplan.integration.domain.model.PushMessage;
import com.bank.cutplan.integration.domain.model.PushReceipt;
import com.bank.cutplan.integration.domain.repository.MessagePushGateway;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * 消息推送的 HTTP 适配器（T-S5-01）。
 *
 * <p>「受理」与「送达」是两件事：这里只认受理回执，送达结果由对端凭
 * {@code messageId} 异步查询——把它做成本系统同步等待会在短信网关慢时拖垮请求线程。
 */
public class HttpMessagePushGateway implements MessagePushGateway {

    private final JsonHttpClient client;

    public HttpMessagePushGateway(JsonHttpClient client) {
        this.client = client;
    }

    public static HttpMessagePushGateway create(String baseUrl, String token, int connectTimeoutMs,
                                         int requestTimeoutMs) {
        return new HttpMessagePushGateway(new JsonHttpClient(baseUrl, token, "消息推送系统",
            connectTimeoutMs, requestTimeoutMs));
    }

    @Override
    public PushReceipt send(PushMessage message) {
        var body = client.newObject();
        body.put("channel", message.channel().name());
        var receivers = body.putArray("receivers");
        message.receivers().forEach(receivers::add);
        body.put("templateCode", message.templateCode());
        var params = body.putObject("params");
        message.params().forEach(params::put);
        body.put("idempotencyKey", message.idempotencyKey());

        String response = client.post("/messages", body.toString(), message.idempotencyKey());
        return toReceipt(response);
    }

    private PushReceipt toReceipt(String body) {
        if (body == null || body.isBlank()) {
            // 对端 2xx 但没回执体：按受理处理但无 messageId，后续无法查送达，属对端缺陷
            return new PushReceipt(null, true, "对端未返回回执体");
        }
        JsonNode node;
        try {
            node = client.mapper().readTree(body);
        } catch (Exception e) {
            throw new IllegalStateException("消息推送响应不是合法 JSON", e);
        }
        String messageId = node.path("messageId").isMissingNode() ? null
            : node.path("messageId").asText(null);
        boolean accepted = node.path("accepted").asBoolean(true);
        String reason = node.path("reason").isMissingNode() ? null
            : node.path("reason").asText(null);
        return new PushReceipt(messageId, accepted, reason);
    }
}