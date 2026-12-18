package com.bank.cutplan.adapter.web.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * 协同事件端点（T-S3-11 补）。
 *
 * <p>此前整类零覆盖，而它的三条分支都会「静默错」：
 * 握手带 lastSeq 与 RESUME 帧是两条入口，算出 0 就退化成「只订阅未来」，用户的改动静默丢失；
 * 断档时该发 RESYNC 还是补发，判错就是前端一直显示旧数据；关连接不注销，会话会一直留在推送集合里。
 *
 * <p>会话本身用 Mockito 打桩（{@code WebSocketSession} 是被 Spring 实现的接口，不需要真连接），
 * 总线用真实实现——补发/断档的判定逻辑在总线里，替掉它等于什么都没验。
 */
class PlanEventWebSocketHandlerTest {

    private PlanEventBus bus;
    private PlanEventWebSocketHandler handler;

    @BeforeEach
    void setUp() {
        // 固定时钟：事件里的 ts 才不会因为「跑测试的时刻」不同而不稳定
        bus = new PlanEventBus(Clock.fixed(Instant.parse("2026-12-18T10:00:00Z"), ZoneOffset.UTC));
        handler = new PlanEventWebSocketHandler(bus);
    }

    @Test
    @DisplayName("握手 lastSeq=2：补发序号大于 2 的事件，不重发已确认的")
    void replaysEventsNewerThanHandshakeSeq() throws Exception {
        bus.publish(7L, PlanEvent.TASK_UPDATED, PlanEvent.payload("taskId", "000001"));
        bus.publish(7L, PlanEvent.TASK_UPDATED, PlanEvent.payload("taskId", "000002"));
        bus.publish(7L, PlanEvent.TASK_UPDATED, PlanEvent.payload("taskId", "000003"));

        Session session = new Session("ws://host/api/v1/plans/7/events?planId=7&lastSeq=2");
        handler.afterConnectionEstablished(session.raw);

        assertThat(session.sent()).hasSize(1);
        assertThat(session.sent().get(0)).contains("\"seq\":3").contains("000003");
        assertThat(bus.subscriberCount(7L)).isEqualTo(1);
    }

    @Test
    @DisplayName("lastSeq 解不开（abc）：按 0 处理，全量补发而不是抛异常断连")
    void treatsUnparsableLastSeqAsZero() throws Exception {
        bus.publish(7L, PlanEvent.TASK_UPDATED, PlanEvent.payload("taskId", "000001"));

        Session session = new Session("ws://host/api/v1/plans/7/events?planId=7&lastSeq=abc");
        handler.afterConnectionEstablished(session.raw);

        assertThat(session.sent()).hasSize(1);
        assertThat(session.sent().get(0)).contains("\"seq\":1");
    }

    @Test
    @DisplayName("计划号优先取 attributes 里的 Long，其次才解查询串")
    void prefersPlanIdFromAttributes() throws Exception {
        bus.publish(9L, PlanEvent.TASK_UPDATED, PlanEvent.payload("taskId", "000009"));
        Session session = new Session("ws://host/api/v1/plans/9/events?planId=9&lastSeq=0");
        session.raw.getAttributes().put("planId", 9L);

        handler.afterConnectionEstablished(session.raw);

        assertThat(session.sent()).hasSize(1);
        assertThat(session.sent().get(0)).contains("\"planId\":9");
    }

    @Test
    @DisplayName("断档（缓冲区已淘汰到 lastSeq+1 之后）：下发 RESYNC，不装作补得齐")
    void sendsResyncWhenBufferHasGap() throws Exception {
        for (int i = 1; i <= PlanEventBus.BUFFER_SIZE + 1; i++) {
            bus.publish(7L, PlanEvent.TASK_UPDATED, PlanEvent.payload("n", i));
        }

        Session session = new Session("ws://host/api/v1/plans/7/events?planId=7&lastSeq=0");
        handler.afterConnectionEstablished(session.raw);

        assertThat(session.sent()).hasSize(1);
        assertThat(session.sent().get(0))
            .contains("\"type\":\"RESYNC\"")
            .contains("\"lastSeq\":0");
    }

    @Test
    @DisplayName("RESUME 帧：按帧里的 lastSeq 补发，与握手入口等价")
    void resumesFromTextFrame() throws Exception {
        bus.publish(7L, PlanEvent.TASK_UPDATED, PlanEvent.payload("taskId", "000001"));
        bus.publish(7L, PlanEvent.TASK_UPDATED, PlanEvent.payload("taskId", "000002"));
        Session session = new Session("ws://host/api/v1/plans/7/events?planId=7&lastSeq=2");
        handler.afterConnectionEstablished(session.raw);
        session.sent = new ArrayList<>();

        handler.handleTextMessage(session.raw, new TextMessage("{\"type\":\"RESUME\",\"lastSeq\":1}"));

        assertThat(session.sent()).hasSize(1);
        assertThat(session.sent().get(0)).contains("\"seq\":2");
    }

    @Test
    @DisplayName("未知帧直接忽略：多一条上行帧不该让前端被迫重连")
    void ignoresUnknownFrameType() throws Exception {
        Session session = new Session("ws://host/api/v1/plans/7/events?planId=7&lastSeq=0");
        handler.afterConnectionEstablished(session.raw);
        session.sent = new ArrayList<>();

        handler.handleTextMessage(session.raw, new TextMessage("{\"type\":\"PING\"}"));

        assertThat(session.sent()).isEmpty();
    }

    @Test
    @DisplayName("RESUME 帧但会话未注册（attributes 里没有 PlanSession）：不抛也不发")
    void ignoresResumeWhenSessionNotRegistered() throws Exception {
        Session session = new Session("ws://host/api/v1/plans/7/events?planId=7&lastSeq=0");

        handler.handleTextMessage(session.raw, new TextMessage("{\"type\":\"RESUME\",\"lastSeq\":1}"));

        assertThat(session.sent()).isEmpty();
    }

    @Test
    @DisplayName("断开连接后会话从推送集合里摘掉，重复断开不报错")
    void leavesOnCloseAndToleratesDoubleClose() throws Exception {
        Session session = new Session("ws://host/api/v1/plans/7/events?planId=7&lastSeq=0");
        handler.afterConnectionEstablished(session.raw);
        assertThat(bus.subscriberCount(7L)).isEqualTo(1);

        handler.afterConnectionClosed(session.raw, CloseStatus.NORMAL);
        handler.afterConnectionClosed(session.raw, CloseStatus.NORMAL);

        assertThat(bus.subscriberCount(7L)).isZero();
    }

    @Test
    @DisplayName("URI 缺失 / 无查询串：按 0 处理，不抛空指针")
    void toleratesMissingUriAndQuery() throws Exception {
        Session noUri = new Session(null);
        handler.afterConnectionEstablished(noUri.raw);
        assertThat(bus.subscriberCount(0L)).isEqualTo(1);

        Session noQuery = new Session("ws://host/api/v1/plans/8/events");
        handler.afterConnectionEstablished(noQuery.raw);
        assertThat(bus.subscriberCount(0L)).isEqualTo(2);
    }

    @Test
    @DisplayName("补发报文列表：断档时为空列表，正常时按 seq 升序序列化")
    void replayOfSerialisesReplayEvents() {
        PlanEventBus.Resume gap = new PlanEventBus.Resume(9L, null);
        assertThat(PlanEventWebSocketHandler.replayOf(gap)).isEmpty();

        PlanEvent one = PlanEvent.of(PlanEvent.CHANGE_SET_APPLIED, 7L, 1L,
            PlanEvent.payload("changeSetId", 5), Instant.parse("2026-12-18T10:00:00Z"));
        List<String> texts = PlanEventWebSocketHandler.replayOf(
            new PlanEventBus.Resume(1L, List.of(one)));

        assertThat(texts).hasSize(1);
        assertThat(texts.get(0)).contains("CHANGE_SET_APPLIED").contains("\"seq\":1");
    }

    /** 一个可打桩的浏览器会话，记录服务端下发的报文。 */
    private static final class Session {

        private final WebSocketSession raw = mock(WebSocketSession.class);
        private final Map<String, Object> attributes = new HashMap<>();
        private List<String> sent = new ArrayList<>();

        private Session(String uri) {
            when(raw.getId()).thenReturn("s-" + (uri == null ? "none" : uri.hashCode()));
            when(raw.getAttributes()).thenReturn(attributes);
            when(raw.getUri()).thenReturn(uri == null ? null : URI.create(uri));
            when(raw.isOpen()).thenReturn(true);
            try {
                doAnswer(invocation -> {
                    sent.add(((TextMessage) invocation.getArgument(0)).getPayload());
                    return null;
                }).when(raw).sendMessage(any(TextMessage.class));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        private List<String> sent() {
            return sent;
        }
    }
}
