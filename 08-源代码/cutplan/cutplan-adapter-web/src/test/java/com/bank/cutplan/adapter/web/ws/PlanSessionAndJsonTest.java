package com.bank.cutplan.adapter.web.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * 推送会话与事件序列化的「失败面」。
 *
 * <p>这两个类是整条协同链路的最后一米：前面算得再对，这里抛出去就是
 * 「保存成功但接口报错」，或者一个断线的浏览器拖垮其他人的保存。
 */
@DisplayName("PlanSession / WsJson")
class PlanSessionAndJsonTest {

    private static WebSocketSession openSession() {
        WebSocketSession s = mock(WebSocketSession.class);
        when(s.getId()).thenReturn("sess-1");
        when(s.isOpen()).thenReturn(true);
        return s;
    }

    @Test
    @DisplayName("会话已关闭：直接不发，也不碰 session（避免 IllegalStateException 噪音）")
    void closedSessionIsSkipped() throws Exception {
        WebSocketSession s = mock(WebSocketSession.class);
        when(s.isOpen()).thenReturn(false);

        new PlanSession(s, 7L, "5001").send("{\"type\":\"X\"}");

        verify(s, never()).sendMessage(any());
    }

    @Test
    @DisplayName("断线（IOException）：只记 debug，不往上抛——不能因为一个人掉线让保存失败")
    void brokenPipeIsSwallowed() throws Exception {
        WebSocketSession s = openSession();
        doThrow(new IOException("broken pipe")).when(s).sendMessage(any(TextMessage.class));

        new PlanSession(s, 7L, "5001").send("{\"type\":\"X\"}");

        verify(s).sendMessage(any(TextMessage.class));
    }

    @Test
    @DisplayName("会话正在关闭（IllegalStateException）：同样吞掉")
    void illegalStateIsSwallowed() throws Exception {
        WebSocketSession s = openSession();
        doThrow(new IllegalStateException("The WebSocket session has been closed"))
            .when(s).sendMessage(any(TextMessage.class));

        new PlanSession(s, 7L, "5001").send("{\"type\":\"X\"}");
    }

    @Test
    @DisplayName("正常发送：报文原样交给 session，属性透传 planId/userId/sessionId")
    void sendsTextAndExposesIdentity() throws Exception {
        WebSocketSession s = openSession();
        PlanSession session = new PlanSession(s, 9L, "7002");

        session.send("{\"type\":\"TASK_UPDATED\"}");

        verify(s).sendMessage(new TextMessage("{\"type\":\"TASK_UPDATED\"}"));
        assertThat(session.planId()).isEqualTo(9L);
        assertThat(session.userId()).isEqualTo("7002");
        assertThat(session.sessionId()).isEqualTo("sess-1");
        assertThat(session.isOpen()).isTrue();
    }

    @Test
    @DisplayName("WsJson：正常 Map 序列化成 JSON，中文不转义成 \\uXXXX")
    void writesUtf8Json() {
        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("type", "TASK_UPDATED");
        wire.put("operatorName", "陈黎");

        String json = WsJson.write(wire);

        assertThat(json).contains("\"type\":\"TASK_UPDATED\"").contains("陈黎");
    }

    @Test
    @DisplayName("WsJson：序列化失败退化成只带 type 的兜底报文，不抛异常")
    void fallsBackWhenSerializationFails() {
        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("type", "TASK_UPDATED");
        wire.put("payload", new Object() {
            @SuppressWarnings("unused")
            public String getBoom() {
                throw new IllegalStateException("bad bean");
            }
        });

        String json = WsJson.write(wire);

        assertThat(json).isEqualTo("{\"type\":\"TASK_UPDATED\",\"payload\":{}}");
    }
}
