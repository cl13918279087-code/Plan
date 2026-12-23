package com.bank.cutplan.adapter.web.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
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

/**
 * 握手身份归一（切片 56）：planId 写错不能当成 0 号计划放行。
 */
class WsIdentityInterceptorResidualTest {

    private final WsConfig.IdentityInterceptor interceptor = new WsConfig.IdentityInterceptor();

    private boolean handshake(String uri, Map<String, Object> attributes) throws Exception {
        ServerHttpRequest request = mock(ServerHttpRequest.class);
        when(request.getURI()).thenReturn(URI.create(uri));
        when(request.getHeaders()).thenReturn(new HttpHeaders());
        return interceptor.beforeHandshake(request, mock(ServerHttpResponse.class),
            mock(WebSocketHandler.class), attributes);
    }

    @Test
    @DisplayName("planId 不是数字：拒绝握手，不能落成 planId=0 的公共频道")
    void nonNumericPlanIdRejected() throws Exception {
        Map<String, Object> attributes = new HashMap<>();
        assertThat(handshake("http://localhost/ws/plan?planId=abc", attributes)).isFalse();
        assertThat(attributes.get("planId")).isEqualTo(0L);
    }

    @Test
    @DisplayName("路径里的 planId 是数字：放行并归一为 long")
    void numericPathPlanIdAccepted() throws Exception {
        Map<String, Object> attributes = new HashMap<>();
        assertThat(handshake("http://localhost/ws/plan/1024", attributes)).isTrue();
        assertThat(attributes.get("planId")).isEqualTo(1024L);
        assertThat(attributes.get("userId")).isEqualTo("anonymous");
    }
}