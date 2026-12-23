package com.bank.cutplan.infrastructure.integration.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bank.cutplan.integration.domain.model.ChangeTicket;
import com.bank.cutplan.integration.domain.model.Person;
import com.bank.cutplan.integration.domain.model.PushMessage;
import com.bank.cutplan.integration.domain.model.PushReceipt;
import com.bank.cutplan.integration.domain.model.TicketStatus;
import com.bank.cutplan.integration.domain.model.TicketWriteBack;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 三个 HTTP 适配器对「对端返回脏数据」的反应（切片 46c）。
 *
 * <p>这一簇分支最难在真机上撞到，却最容易静默出错：对端返回一段坏 JSON 或空回执体时，
 * 如果适配器选择「当作查无此人 / 当作受理成功」，业务侧看到的是「数据没了」而不是「对端坏了」，
 * 排查时会一路往上游业务找。因此这里逐一钉死：坏 JSON 必须带系统名抛错，空回执体必须留痕。
 *
 * <p>桩按路径注入坏报文，真实地址到位后这些断言依然成立（只是换 baseUrl）。
 */
class HttpGatewayMalformedResponseTest {

    private static HttpServer server;
    private static String baseUrl;

    /** 桩收到的最后一次回写报文：用来证明「只回状态、不回实际时间」时字段以 null 发出，而非 "null" 或丢字段。 */
    private static volatile String lastWriteBackBody;

    @BeforeAll
    static void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        server.createContext("/change-tickets/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            if (path.endsWith("/write-back")) {
                lastWriteBackBody = new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8);
                respond(exchange, 200, "{}");
            } else if (path.endsWith("CHG-BAD-JSON")) {
                // 被截断的报文：readTree 必抛，落到「不是合法 JSON」分支
                respond(exchange, 200, "{\"ticketNo\":\"CHG-BAD-JSON\",\"title\":");
            } else if (path.endsWith("CHG-BLANK-STATE")) {
                respond(exchange, 200, "{\"ticketNo\":\"CHG-BLANK-STATE\",\"status\":\"   \"}");
            } else if (path.endsWith("CHG-LONG-ERROR")) {
                // 500 且响应体超长：错误信息须被截断，不能把整页 HTML 灌进日志
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < 260; i++) {
                    sb.append("X");
                }
                respond(exchange, 500, sb.toString());
            } else {
                respond(exchange, 404, "{}");
            }
        });

        server.createContext("/persons/", exchange -> {
            if (exchange.getRequestURI().getPath().endsWith("BAD-EMP")) {
                respond(exchange, 200, "<html>502 Bad Gateway</html>");
            } else {
                respond(exchange, 404, "{}");
            }
        });

        server.createContext("/departments/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            if (path.contains("D-WRAPPED")) {
                // 对端第二种风格：{items:[...]} 包装
                respond(exchange, 200, """
                    {"items":[{"employeeNo":"10001","name":"张三","active":true},
                              {"employeeNo":"10002","name":"李四"}]}
                    """);
            } else if (path.contains("D-BAD")) {
                respond(exchange, 200, "{\"items\":[,]}");
            } else {
                respond(exchange, 404, "{}");
            }
        });

        server.createContext("/messages", exchange -> {
            String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
            if ("BLANK-KEY".equals(key)) {
                // 2xx 但空回执体：对端缺陷，不能当成「有 messageId 且已受理」
                respond(exchange, 200, "");
            } else if ("BAD-JSON-KEY".equals(key)) {
                respond(exchange, 200, "OK");
            } else if ("REJECT-KEY".equals(key)) {
                // 对端拒收且不回 reason：受理结果与原因都得如实反映，不能补默认值
                respond(exchange, 200, "{\"accepted\":false}");
            } else if ("REJECT-REASON-KEY".equals(key)) {
                respond(exchange, 200, "{\"accepted\":false,\"reason\":\"手机号已停机\"}");
            } else {
                respond(exchange, 200, "{\"messageId\":\"MSG-1\",\"accepted\":true}");
            }
        });

        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stopStub() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        // 空体必须用 -1：传 0 会变成 chunked，客户端读到的是「有体但零字节」的另一种语义
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static PushMessage push(String key) {
        return new PushMessage(PushMessage.Channel.SMS, List.of("10001"),
            "PLAN_REMIND", Map.of(), key);
    }

    @Test
    @DisplayName("变更单：响应非法 JSON 时带系统名抛错，不静默当成「单号不存在」")
    void changeTicketBadJsonFailsLoudly() {
        HttpChangeTicketGateway gateway = HttpChangeTicketGateway.create(baseUrl, null, 1000, 2000);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> gateway.fetch("CHG-BAD-JSON"));
        assertTrue(error.getMessage().contains("变更单响应不是合法 JSON"), error.getMessage());
    }

    @Test
    @DisplayName("变更单：状态字段为空白时判不可排期（与未知状态同口径）")
    void blankStatusIsNotSchedulable() {
        HttpChangeTicketGateway gateway = HttpChangeTicketGateway.create(baseUrl, null, 1000, 2000);

        ChangeTicket ticket = gateway.fetch("CHG-BLANK-STATE").orElseThrow();

        assertNull(ticket.status());
        assertFalse(ticket.schedulable());
    }

    @Test
    @DisplayName("变更单：对端 500 且响应体超长时，错误信息截断到 200 字并带系统名")
    void longErrorBodyIsTruncated() {
        HttpChangeTicketGateway gateway = HttpChangeTicketGateway.create(baseUrl, null, 1000, 2000);

        BusinessException error = assertThrows(BusinessException.class,
            () -> gateway.fetch("CHG-LONG-ERROR"));

        assertEquals(ErrorCode.E10006, error.code());
        String detail = String.valueOf(error.args()[0]);
        assertTrue(detail.startsWith("变更单系统 HTTP 500"), detail);
        assertTrue(detail.endsWith("…"), detail);
        assertTrue(detail.length() < 230, "截断后仍过长：" + detail.length());
    }

    @Test
    @DisplayName("组织人员：响应非法 JSON 时抛错，不静默返回「查无此人」")
    void personBadJsonFailsLoudly() {
        HttpOrgDirectoryGateway gateway = HttpOrgDirectoryGateway.create(baseUrl, null, 1000, 2000);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> gateway.findByEmployeeNo("BAD-EMP"));
        assertTrue(error.getMessage().contains("组织人员响应不是合法 JSON"), error.getMessage());
    }

    @Test
    @DisplayName("组织人员：部门人员被 {items:[...]} 包装时仍能解析，不静默返回空部门")
    void wrappedItemsAreParsed() {
        HttpOrgDirectoryGateway gateway = HttpOrgDirectoryGateway.create(baseUrl, null, 1000, 2000);

        List<Person> people = gateway.listByDept("D-WRAPPED");

        assertEquals(2, people.size());
        assertTrue(people.get(1).active(), "缺省 active 缺省应为在职");
    }

    @Test
    @DisplayName("组织人员：部门人员报文非法 JSON 时抛错，不退化成空列表")
    void deptBadJsonFailsLoudly() {
        HttpOrgDirectoryGateway gateway = HttpOrgDirectoryGateway.create(baseUrl, null, 1000, 2000);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> gateway.listByDept("D-BAD"));
        assertTrue(error.getMessage().contains("组织人员响应不是合法 JSON"), error.getMessage());
    }

    @Test
    @DisplayName("变更单回写：只回状态、无实际时间时，时间字段以 null 发出而不是丢字段")
    void partialWriteBackKeepsNullFields() {
        HttpChangeTicketGateway gateway = HttpChangeTicketGateway.create(baseUrl, null, 1000, 2000);

        gateway.writeBack(new TicketWriteBack("CHG-20261220-002", TicketStatus.REJECTED,
            null, null, "风险复核未通过", "IT-WB-PARTIAL"));

        String body = String.valueOf(lastWriteBackBody);
        assertTrue(body.contains("\"status\":\"REJECTED\""), body);
        assertTrue(body.contains("\"actualStart\":null"), body);
        assertTrue(body.contains("\"actualFinish\":null"), body);
    }

    @Test
    @DisplayName("消息推送：对端拒收且无 reason、无 messageId 时字段为 null，不补默认原因")
    void rejectedReceiptWithoutReason() {
        HttpMessagePushGateway gateway = HttpMessagePushGateway.create(baseUrl, null, 1000, 2000);

        PushReceipt receipt = gateway.send(push("REJECT-KEY"));

        assertFalse(receipt.accepted());
        assertNull(receipt.messageId());
        assertNull(receipt.reason());
    }

    @Test
    @DisplayName("消息推送：对端拒收时原因原文直达调用方，不被吞成「未知原因」")
    void rejectedReceiptKeepsReason() {
        HttpMessagePushGateway gateway = HttpMessagePushGateway.create(baseUrl, null, 1000, 2000);

        PushReceipt receipt = gateway.send(push("REJECT-REASON-KEY"));

        assertFalse(receipt.accepted());
        assertEquals("手机号已停机", receipt.reason());
    }

    @Test
    @DisplayName("变更单回写：无状态、只回实际时间时，status 以 null 发出而非字符串 \"null\"")
    void writeBackWithoutStatusSendsJsonNull() {
        HttpChangeTicketGateway gateway = HttpChangeTicketGateway.create(baseUrl, null, 1000, 2000);

        gateway.writeBack(new TicketWriteBack("CHG-20261220-003", null,
            java.time.LocalDateTime.of(2026, 12, 20, 22, 0), null, "仅回实际开始", "IT-WB-NOSTATUS"));

        String body = String.valueOf(lastWriteBackBody);
        assertTrue(body.contains("\"status\":null"), body);
        assertTrue(body.contains("\"actualStart\":\"2026-12-20T22:00\""), body);
    }

    @Test
    @DisplayName("消息推送：2xx 但回执体为空时按受理处理但标记无 messageId，不伪造受理凭据")
    void blankReceiptBodyIsMarked() {
        HttpMessagePushGateway gateway = HttpMessagePushGateway.create(baseUrl, null, 1000, 2000);

        PushReceipt receipt = gateway.send(push("BLANK-KEY"));

        assertTrue(receipt.accepted());
        assertNull(receipt.messageId());
        assertEquals("对端未返回回执体", receipt.reason());
    }

    @Test
    @DisplayName("消息推送：回执体非法 JSON 时抛错，不把发送结果当成失败并重发")
    void pushBadJsonFailsLoudly() {
        HttpMessagePushGateway gateway = HttpMessagePushGateway.create(baseUrl, null, 1000, 2000);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> gateway.send(push("BAD-JSON-KEY")));
        assertTrue(error.getMessage().contains("消息推送响应不是合法 JSON"), error.getMessage());
    }

    @Test
    @DisplayName("消息推送：回执只给 accepted 无 reason 时 reason 为 null，不塞假原因")
    void missingReasonStaysNull() {
        HttpMessagePushGateway gateway = HttpMessagePushGateway.create(baseUrl, null, 1000, 2000);

        PushReceipt receipt = gateway.send(push("OK-KEY"));

        assertEquals("MSG-1", receipt.messageId());
        assertNull(receipt.reason());
    }
}
