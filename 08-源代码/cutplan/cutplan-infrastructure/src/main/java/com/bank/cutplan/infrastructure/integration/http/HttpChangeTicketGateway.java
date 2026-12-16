package com.bank.cutplan.infrastructure.integration.http;

import com.bank.cutplan.integration.domain.model.ChangeTicket;
import com.bank.cutplan.integration.domain.model.TicketStatus;
import com.bank.cutplan.integration.domain.model.TicketWriteBack;
import com.bank.cutplan.integration.domain.repository.ChangeTicketGateway;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 变更单系统的 HTTP 适配器（T-S5-01）。
 *
 * <p>报文映射集中在这一个类里：对端把 {@code plannedStart} 改成 {@code plan_start}
 * 或把状态塞进嵌套对象，都只改这里，用例层与端口不动。
 *
 * <p>对端 404 视为「单号不存在」给空，而不是抛错——拼错单号是用户输入问题，
 * 不该表现成「变更单系统挂了」。
 */
public class HttpChangeTicketGateway implements ChangeTicketGateway {

    private final JsonHttpClient client;

    public HttpChangeTicketGateway(JsonHttpClient client) {
        this.client = client;
    }

    public static HttpChangeTicketGateway create(String baseUrl, String token, int connectTimeoutMs,
                                          int requestTimeoutMs) {
        return new HttpChangeTicketGateway(new JsonHttpClient(baseUrl, token, "变更单系统",
            connectTimeoutMs, requestTimeoutMs));
    }

    @Override
    public Optional<ChangeTicket> fetch(String ticketNo) {
        return client.get("/change-tickets/" + ticketNo).map(body -> toTicket(parse(body)));
    }

    @Override
    public void writeBack(TicketWriteBack writeBack) {
        var body = client.newObject();
        body.put("ticketNo", writeBack.ticketNo());
        body.put("status", writeBack.status() == null ? null : writeBack.status().name());
        body.put("actualStart", writeBack.actualStart() == null ? null
            : writeBack.actualStart().toString());
        body.put("actualFinish", writeBack.actualFinish() == null ? null
            : writeBack.actualFinish().toString());
        body.put("remark", writeBack.remark());
        body.put("idempotencyKey", writeBack.idempotencyKey());
        client.post("/change-tickets/" + writeBack.ticketNo() + "/write-back",
            body.toString(), writeBack.idempotencyKey());
    }

    private JsonNode parse(String body) {
        try {
            return client.mapper().readTree(body);
        } catch (Exception e) {
            throw new IllegalStateException("变更单响应不是合法 JSON", e);
        }
    }

    private ChangeTicket toTicket(JsonNode node) {
        return new ChangeTicket(
            text(node, "ticketNo"),
            text(node, "title"),
            status(text(node, "status")),
            time(node, "plannedStart"),
            time(node, "plannedFinish"),
            text(node, "ownerNo"),
            text(node, "deptCode"));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static LocalDateTime time(JsonNode node, String field) {
        String value = text(node, field);
        return value == null || value.isBlank() ? null : LocalDateTime.parse(value);
    }

    /**
     * 未知状态映射为 null（→ 不可排期）而不是抛错：对端新增中间态时，
     * 本系统应当「保守地不让排期」，而不是整条联调链路因一个陌生枚举失败。
     */
    private static TicketStatus status(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return TicketStatus.valueOf(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
