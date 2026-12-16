package com.bank.cutplan.infrastructure.integration.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bank.cutplan.integration.domain.model.ChangeTicket;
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
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * HTTP 适配器契约测试（T-S5-01）。
 *
 * <p>跑在本机 {@link HttpServer} 桩上，因此**不需要真实对端也能证明适配器守约**：
 * 幂等键去重、404 语义、离职人员可查、非 2xx 翻 E10006。
 * 真实地址到位后，只需把桩换成对端地址重跑同一组断言。
 */
class HttpIntegrationGatewayContractTest {

    private static HttpServer server;
    private static String baseUrl;

    /** 以幂等键为键去重：同一键回写两次，桩只落一条——模拟对端幂等承诺。 */
    private static final Set<String> WRITE_BACK_KEYS = ConcurrentHashMap.newKeySet();
    private static final Set<String> PUSH_KEYS = ConcurrentHashMap.newKeySet();

    @BeforeAll
    static void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // 只用一个前缀 context：HttpServer 按最长前缀匹配，单独注册的子路径会盖掉
        // write-back 分支，让幂等计数永远为 0（这类“测试自己骗自己”必须先拆掉）
        server.createContext("/change-tickets/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            if (path.endsWith("/write-back")) {
                String key = String.valueOf(exchange.getRequestHeaders()
                    .getFirst("Idempotency-Key"));
                WRITE_BACK_KEYS.add(key);
                respond(exchange, 200, "{}");
            } else if (path.endsWith("CHG-20261220-001")) {
                respond(exchange, 200, """
                    {"ticketNo":"CHG-20261220-001","title":"核心系统版本升级","status":"APPROVED",
                     "plannedStart":"2026-12-20T22:00:00","plannedFinish":"2026-12-21T02:00:00",
                     "ownerNo":"10001","deptCode":"D-IT-01"}
                    """);
            } else if (path.endsWith("CHG-UNKNOWN-STATE")) {
                respond(exchange, 200, """
                    {"ticketNo":"CHG-UNKNOWN-STATE","status":"ARCHIVED_PENDING","ownerNo":"10001"}
                    """);
            } else {
                // 其余单号一律 404：桩只需覆盖「存在 / 不存在」两种语义
                respond(exchange, 404, "{\"message\":\"not found\"}");
            }
        });
        server.createContext("/persons/10003", exchange ->
            respond(exchange, 200, """
                {"employeeNo":"10003","name":"王五","deptCode":"D-IT-01",
                 "deptName":"信息技术一部","active":false}
                """));
        server.createContext("/persons/", exchange -> respond(exchange, 404, "{}"));
        server.createContext("/departments/D-IT-01/persons", exchange ->
            respond(exchange, 200, """
                [{"employeeNo":"10001","name":"张三","deptCode":"D-IT-01","deptName":"信息技术一部","active":true},
                 {"employeeNo":"10003","name":"王五","deptCode":"D-IT-01","deptName":"信息技术一部","active":false}]
                """));
        server.createContext("/departments/", exchange -> respond(exchange, 404, "{}"));
        server.createContext("/messages", exchange -> {
            String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
            if ("FAIL-KEY".equals(key)) {
                respond(exchange, 500, "{\"message\":\"gateway down\"}");
                return;
            }
            // 同键第二次返回同一 messageId：等价于对端按幂等键复用受理结果
            boolean first = PUSH_KEYS.add(key);
            respond(exchange, 200, "{\"messageId\":\"MSG-" + Math.abs(String.valueOf(key).hashCode())
                + "\",\"accepted\":true,\"first\":" + first + "}");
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
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static HttpChangeTicketGateway ticketGateway() {
        return HttpChangeTicketGateway.create(baseUrl, "test-token", 1000, 2000);
    }

    @Test
    @DisplayName("变更单：正常单映射为可排期，未知名给空（不抛错）")
    void fetchTicket() {
        ChangeTicket ticket = ticketGateway().fetch("CHG-20261220-001").orElseThrow();

        assertEquals(TicketStatus.APPROVED, ticket.status());
        assertTrue(ticket.schedulable());
        assertEquals(LocalDateTime.of(2026, 12, 20, 22, 0), ticket.plannedStart());
        assertTrue(ticketGateway().fetch("CHG-NOT-EXIST").isEmpty());
    }

    @Test
    @DisplayName("变更单：对端新增未知状态时保守判不可排期，不拖垮链路")
    void unknownStatusIsNotSchedulable() {
        ChangeTicket ticket = ticketGateway().fetch("CHG-UNKNOWN-STATE").orElseThrow();

        assertFalse(ticket.schedulable());
    }

    @Test
    @DisplayName("变更单回写：同幂等键重试，对端只落一条")
    void writeBackIsIdempotentOnPeer() {
        LocalDateTime start = LocalDateTime.of(2026, 12, 20, 22, 0);
        TicketWriteBack writeBack = new TicketWriteBack("CHG-20261220-001", TicketStatus.COMPLETED,
            start, start.plusHours(3), "实施完成", "IT-WB-001");

        ticketGateway().writeBack(writeBack);
        ticketGateway().writeBack(writeBack);

        assertEquals(1, WRITE_BACK_KEYS.size(), "对端按幂等键只应落一条");
    }

    @Test
    @DisplayName("组织人员：离职人员仍可查；部门列表完整；未知工号给空")
    void orgDirectory() {
        HttpOrgDirectoryGateway gateway = HttpOrgDirectoryGateway.create(baseUrl, null, 1000, 2000);

        assertFalse(gateway.findByEmployeeNo("10003").orElseThrow().active());
        assertEquals(2, gateway.listByDept("D-IT-01").size());
        assertTrue(gateway.findByEmployeeNo("99999").isEmpty());
    }

    @Test
    @DisplayName("消息推送：回执带 messageId，同幂等键重发复用受理结果")
    void pushMessage() {
        HttpMessagePushGateway gateway = HttpMessagePushGateway.create(baseUrl, null, 1000, 2000);
        PushMessage message = new PushMessage(PushMessage.Channel.IM, List.of("10001"),
            "PLAN_REMIND", Map.of("planName", "12月投产"), "PUSH-KEY-1");

        PushReceipt first = gateway.send(message);
        PushReceipt second = gateway.send(message);

        assertTrue(first.accepted());
        assertNotNull(first.messageId());
        assertEquals(first.messageId(), second.messageId());
    }

    @Test
    @DisplayName("非 2xx 一律翻 E10006：不把对端故障暴露成系统繁忙")
    void non2xxBecomesE10006() {
        HttpMessagePushGateway gateway = HttpMessagePushGateway.create(baseUrl, null, 1000, 2000);
        PushMessage message = new PushMessage(PushMessage.Channel.SMS, List.of("10001"),
            "PLAN_REMIND", Map.of(), "FAIL-KEY");

        BusinessException error = assertThrows(BusinessException.class, () -> gateway.send(message));
        assertEquals(ErrorCode.E10006, error.code());
    }

    @Test
    @DisplayName("连不上对端同样翻 E10006，而不是 IOException 冒到用例层")
    void connectionFailureBecomesE10006() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        HttpChangeTicketGateway gateway = HttpChangeTicketGateway.create(
            "http://127.0.0.1:" + closedPort, null, 300, 500);

        BusinessException error = assertThrows(BusinessException.class,
            () -> gateway.fetch("CHG-20261220-001"));
        assertEquals(ErrorCode.E10006, error.code());
    }
}
