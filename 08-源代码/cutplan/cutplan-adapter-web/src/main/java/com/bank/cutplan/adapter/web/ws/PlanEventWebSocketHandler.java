package com.bank.cutplan.adapter.web.ws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * 计划协同事件端点（T-S3-11，设计 §7.4）。
 *
 * <p>协议极简：连上就待在计划频道里，唯一要处理的上行帧是
 * {@code {"type":"RESUME","lastSeq":N}}。
 *
 * <p>为什么握手时就把 lastSeq 放在 URL 查询串里、还要额外支持 RESUME 帧：
 * 浏览器 {@code WebSocket} 构造函数无法自定义头，但可以把 lastSeq 拼进查询串；
 * 而断线重连时前端拿的是内存里的最新 seq，两者都要能用，所以两条入口都实现。
 *
 * <p>补不到（断档）就下发 {@code RESYNC}，前端整页重拉——设计 §9.6 第 4 条
 * 明确不做离线合并：合并规则比重新拉一次更容易出错。
 */
@Component
public class PlanEventWebSocketHandler extends TextWebSocketHandler {

    private static final Logger LOG = LoggerFactory.getLogger(PlanEventWebSocketHandler.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String ATTR_SESSION = "cutplan.planSession";

    private final PlanEventBus bus;

    public PlanEventWebSocketHandler(PlanEventBus bus) {
        this.bus = bus;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        long planId = planIdOf(session);
        String userId = String.valueOf(session.getAttributes().get("userId"));        PlanSession planSession = bus.join(planId, session, userId);
        session.getAttributes().put(ATTR_SESSION, planSession);
        LOG.debug("协同连接建立 plan={} user={} session={}", planId, userId, session.getId());

        // 握手 URL 里带的 lastSeq 优先：前端首次连接时它是 0，等价于「只订阅未来」
        long lastSeq = longParam(session, "lastSeq");
        resume(planSession, lastSeq);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        JsonNode root = MAPPER.readTree(message.getPayload());
        String type = root.path("type").asText("");
        if (!"RESUME".equals(type)) {
            // 未知帧直接忽略：协议只有一条上行帧，多一条也无害，报错反而让前端重连
            return;
        }
        Object attr = session.getAttributes().get(ATTR_SESSION);
        if (attr instanceof PlanSession planSession) {
            resume(planSession, root.path("lastSeq").asLong(0L));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Object attr = session.getAttributes().get(ATTR_SESSION);
        if (attr instanceof PlanSession planSession) {
            bus.leave(planSession.planId(), planSession);
        }
        LOG.debug("协同连接关闭 session={} status={}", session.getId(), status);
    }

    /** 补发或下发 RESYNC。 */
    private void resume(PlanSession session, long lastSeq) {
        PlanEventBus.Resume result = bus.resume(session.planId(), lastSeq);
        if (result.needsResync()) {
            session.send(WsJson.write(Map.of(
                "type", PlanEvent.RESYNC,
                "planId", session.planId(),
                "seq", result.currentSeq(),
                "payload", Map.of("lastSeq", lastSeq),
                "ts", java.time.Instant.now().toString())));
            return;
        }
        for (PlanEvent event : result.replay()) {
            session.send(WsJson.write(event.toWire()));
        }
    }

    private static long planIdOf(WebSocketSession session) {
        Object attr = session.getAttributes().get("planId");
        if (attr instanceof Long planId) {
            return planId;
        }
        return longParam(session, "planId");
    }

    /** 从握手 URI 的查询串取参数（路径变量由 {@link WsConfig} 先归一成查询串）。 */
    private static long longParam(WebSocketSession session, String name) {
        // 取一次：getUri() 声明为可空，连写两次会让 SpotBugs 认为第二次可能为空
        java.net.URI uri = session.getUri();
        if (uri == null) {
            return 0L;
        }
        String query = uri.getQuery();
        if (query == null) {
            return 0L;
        }
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && name.equals(pair.substring(0, eq))) {
                try {
                    return Long.parseLong(pair.substring(eq + 1));
                } catch (NumberFormatException e) {
                    return 0L;
                }
            }
        }
        return 0L;
    }

    /** 测试辅助：一次补发的报文列表。 */
    static List<String> replayOf(PlanEventBus.Resume resume) {
        List<String> out = new ArrayList<>();
        if (resume.replay() != null) {
            resume.replay().forEach(event -> out.add(WsJson.write(event.toWire())));
        }
        return out;
    }
}
