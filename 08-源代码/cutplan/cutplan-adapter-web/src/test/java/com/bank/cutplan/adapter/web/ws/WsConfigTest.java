package com.bank.cutplan.adapter.web.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistration;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * WebSocket 握手拦截器：决定「连不连」与「连上后算谁」。
 *
 * <p>这段代码只有两件事，但两件都错不得：
 * 解析不出 planId 必须**拒绝握手**（否则订阅到 0 号频道，谁也收不到消息却以为通了）；
 * 身份缺失退化成 {@code anonymous} 而不是 null（下游日志模板直接拼字符串）。
 */
@DisplayName("WsConfig / IdentityInterceptor")
class WsConfigTest {

    private final WsConfig.IdentityInterceptor interceptor = new WsConfig.IdentityInterceptor();
    private final WebSocketHandler wsHandler = mock(WebSocketHandler.class);
    private final ServerHttpResponse response = mock(ServerHttpResponse.class);

    private static ServerHttpRequest request(String uri, String headerUserId) {
        ServerHttpRequest req = mock(ServerHttpRequest.class);
        when(req.getURI()).thenReturn(URI.create(uri));
        HttpHeaders headers = new HttpHeaders();
        if (headerUserId != null) {
            headers.set("X-User-Id", headerUserId);
        }
        when(req.getHeaders()).thenReturn(headers);
        return req;
    }

    private boolean handshake(ServerHttpRequest req, Map<String, Object> attrs) throws Exception {
        return interceptor.beforeHandshake(req, response, wsHandler, attrs);
    }

    @Test
    @DisplayName("路径带 planId + 头带身份：放行，属性里是数字 planId 与真实用户")
    void acceptsPathPlanIdAndHeaderUser() throws Exception {
        Map<String, Object> attrs = new HashMap<>();

        boolean ok = handshake(request("ws://host/ws/plan/42", "5001"), attrs);

        assertThat(ok).isTrue();
        assertThat(attrs).containsEntry("planId", 42L).containsEntry("userId", "5001");
    }

    @Test
    @DisplayName("浏览器连不了头：退化成 ?userId= 查询参数")
    void fallsBackToQueryUserId() throws Exception {
        Map<String, Object> attrs = new HashMap<>();

        boolean ok = handshake(request("ws://host/ws/plan/42?userId=7002", null), attrs);

        assertThat(ok).isTrue();
        assertThat(attrs).containsEntry("userId", "7002");
    }

    @Test
    @DisplayName("头与查询串都给：头优先（网关注入的可信度高于前端自报）")
    void headerWinsOverQuery() throws Exception {
        Map<String, Object> attrs = new HashMap<>();

        handshake(request("ws://host/ws/plan/42?userId=spoofed", "5001"), attrs);

        assertThat(attrs).containsEntry("userId", "5001");
    }

    @Test
    @DisplayName("无变量的 /ws/plan：从 ?planId= 取，放行")
    void acceptsQueryPlanId() throws Exception {
        Map<String, Object> attrs = new HashMap<>();

        boolean ok = handshake(request("ws://host/ws/plan?planId=9&userId=5001", null), attrs);

        assertThat(ok).isTrue();
        assertThat(attrs).containsEntry("planId", 9L);
    }

    @Test
    @DisplayName("查不到 planId：拒绝握手，但属性仍写 0 而不是 null")
    void rejectsWithoutPlanId() throws Exception {
        Map<String, Object> attrs = new HashMap<>();

        boolean ok = handshake(request("ws://host/ws/plan", null), attrs);

        assertThat(ok).as("订阅 0 号频道等于假连接，必须拒绝").isFalse();
        assertThat(attrs).containsEntry("planId", 0L).containsEntry("userId", "anonymous");
    }

    @Test
    @DisplayName("planId 非数字 / 为 0 / 负数：都拒绝")
    void rejectsInvalidPlanId() throws Exception {
        assertThat(handshake(request("ws://host/ws/plan/abc", null), new HashMap<>())).isFalse();
        assertThat(handshake(request("ws://host/ws/plan?planId=0", null), new HashMap<>())).isFalse();
        assertThat(handshake(request("ws://host/ws/plan?planId=-3", null), new HashMap<>())).isFalse();
    }

    @Test
    @DisplayName("路径末尾是斜杠或取不到尾段：当作没有 planId，不抛异常")
    void handlesTrailingSlash() throws Exception {
        assertThat(handshake(request("ws://host/ws/plan/", null), new HashMap<>())).isFalse();
        assertThat(handshake(request("ws://host/ws/plan/42/extra", null), new HashMap<>())).isFalse();
    }

    @Test
    @DisplayName("身份是空白串：同样退化成 anonymous")
    void blankUserBecomesAnonymous() throws Exception {
        Map<String, Object> attrs = new HashMap<>();

        handshake(request("ws://host/ws/plan/42", "   "), attrs);

        assertThat(attrs).containsEntry("userId", "anonymous");
    }

    @Test
    @DisplayName("afterHandshake 空实现：不因握手异常二次抛错")
    void afterHandshakeIsNoOp() throws Exception {
        interceptor.afterHandshake(request("ws://host/ws/plan/42", null), response, wsHandler,
            new IllegalStateException("握手失败"));
    }

    @Test
    @DisplayName("注册两条映射（带变量与无变量），都挂拦截器且放开 Origin")
    void registersBothMappings() {
        WebSocketHandlerRegistry registry = mock(WebSocketHandlerRegistry.class);
        WebSocketHandlerRegistration reg = mock(WebSocketHandlerRegistration.class);
        when(registry.addHandler(any(), any(String.class))).thenReturn(reg);
        when(reg.addInterceptors(any(org.springframework.web.socket.server.HandshakeInterceptor.class)))
            .thenReturn(reg);
        when(reg.setAllowedOriginPatterns(any(String[].class))).thenReturn(reg);
        PlanEventWebSocketHandler handler = mock(PlanEventWebSocketHandler.class);

        new WsConfig(handler).registerWebSocketHandlers(registry);

        verify(registry).addHandler(handler, "/ws/plan/{planId}");
        verify(registry).addHandler(handler, "/ws/plan");
        verify(reg, times(2)).addInterceptors(any(org.springframework.web.socket.server.HandshakeInterceptor.class));
        verify(reg, times(2)).setAllowedOriginPatterns(eq("*"));
    }
}