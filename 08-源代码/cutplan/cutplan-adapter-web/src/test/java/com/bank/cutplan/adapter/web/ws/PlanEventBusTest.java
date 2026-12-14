package com.bank.cutplan.adapter.web.ws;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 计划事件总线（T-S3-11，设计 §7.4）。
 *
 * <p>盯住三件事：序号每计划独立且递增、缓冲只留最近 500 条、断档时能判定补不齐。
 * 这三条错了不会让页面立刻崩，只会让两个人看到的时间悄悄不一样，很难查。
 */
class PlanEventBusTest {

    private static final Clock FIXED = Clock.fixed(Instant.parse("2026-12-14T01:00:00Z"),
        ZoneOffset.UTC);

    @Test
    @DisplayName("序号每计划独立从 1 递增：两个计划互不影响")
    void seqIsPerPlan() {
        PlanEventBus bus = new PlanEventBus(FIXED);

        assertThat(bus.publish(1L, PlanEvent.TASK_UPDATED, Map.of()).seq()).isEqualTo(1L);
        assertThat(bus.publish(2L, PlanEvent.TASK_UPDATED, Map.of()).seq()).isEqualTo(1L);
        assertThat(bus.publish(1L, PlanEvent.TASK_UPDATED, Map.of()).seq()).isEqualTo(2L);
    }

    @Test
    @DisplayName("信封字段齐全：type/planId/seq/payload/ts")
    void envelopeCarriesAllFields() {
        PlanEventBus bus = new PlanEventBus(FIXED);
        PlanEvent event = bus.publish(1024L, PlanEvent.LOCK_ACQUIRED,
            PlanEvent.payload("taskPk", 88245L, "operatorName", "张三"));

        Map<String, Object> wire = event.toWire();
        assertThat(wire).containsEntry("type", "LOCK_ACQUIRED")
            .containsEntry("planId", 1024L)
            .containsEntry("seq", 1L)
            .containsEntry("ts", "2026-12-14T01:00:00Z");
        assertThat(wire.get("payload")).isEqualTo(Map.of("taskPk", 88245L, "operatorName", "张三"));
    }

    @Test
    @DisplayName("补发：lastSeq 之后的事件按 seq 升序全给")
    void resumeReplaysAfterLastSeq() {
        PlanEventBus bus = new PlanEventBus(FIXED);
        for (int i = 0; i < 5; i++) {
            bus.publish(7L, PlanEvent.TASK_UPDATED, Map.of("i", i));
        }

        PlanEventBus.Resume resume = bus.resume(7L, 2L);
        assertThat(resume.needsResync()).isFalse();
        assertThat(resume.replay()).extracting(PlanEvent::seq).containsExactly(3L, 4L, 5L);
    }

    @Test
    @DisplayName("从 0 补发：拿到缓冲里全部事件（新连上的页面靠它对齐现场）")
    void resumeFromZeroReplaysBuffer() {
        PlanEventBus bus = new PlanEventBus(FIXED);
        bus.publish(7L, PlanEvent.TASK_UPDATED, Map.of());
        bus.publish(7L, PlanEvent.TASK_UPDATED, Map.of());

        assertThat(bus.resume(7L, 0L).replay()).hasSize(2);
    }

    @Test
    @DisplayName("超过 500 条后最旧的被淘汰，断档判定为补不齐（需 RESYNC）")
    void ringBufferEvictsOldestAndReportsGap() {
        PlanEventBus bus = new PlanEventBus(FIXED);
        for (int i = 0; i < PlanEventBus.BUFFER_SIZE + 10; i++) {
            bus.publish(9L, PlanEvent.TASK_UPDATED, Map.of("i", i));
        }

        assertThat(bus.currentSeq(9L)).isEqualTo(PlanEventBus.BUFFER_SIZE + 10L);
        // 缓冲从 seq=11 起：lastSeq=1 补不齐
        assertThat(bus.resume(9L, 1L).needsResync()).isTrue();
        // lastSeq=505 能补上 506..510
        PlanEventBus.Resume ok = bus.resume(9L, 505L);
        assertThat(ok.needsResync()).isFalse();
        assertThat(ok.replay()).extracting(PlanEvent::seq).containsExactly(506L, 507L, 508L, 509L, 510L);
    }

    @Test
    @DisplayName("没有任何事件的计划：从 0 连上不报断档，补发为空")
    void resumeOnEmptyPlan() {
        PlanEventBus bus = new PlanEventBus(FIXED);

        PlanEventBus.Resume resume = bus.resume(404L, 0L);
        assertThat(resume.needsResync()).isFalse();
        assertThat(resume.replay()).isEmpty();
        assertThat(resume.currentSeq()).isZero();
    }

    @Test
    @DisplayName("推送只发给本计划的在线会话，断开后不再收")
    void publishFansOutToSubscribersOfSamePlan() throws Exception {
        PlanEventBus bus = new PlanEventBus(FIXED);
        FakeSession inPlan = new FakeSession("s1");
        FakeSession otherPlan = new FakeSession("s2");

        PlanSession mine = bus.join(11L, inPlan, "1001");
        bus.join(12L, otherPlan, "1002");
        assertThat(bus.subscriberCount(11L)).isEqualTo(1);

        bus.publish(11L, PlanEvent.TASK_UPDATED, PlanEvent.payload("taskPk", 500L));

        assertThat(inPlan.sent()).hasSize(1);
        assertThat(inPlan.sent().get(0)).contains("\"type\":\"TASK_UPDATED\"").contains("500");
        assertThat(otherPlan.sent()).isEmpty();

        bus.leave(11L, mine);
        assertThat(bus.subscriberCount(11L)).isZero();
        bus.publish(11L, PlanEvent.TASK_UPDATED, Map.of());
        assertThat(inPlan.sent()).hasSize(1);
    }

    /** 最小的 WebSocketSession 替身：只关心「发了什么」。 */
    static class FakeSession implements org.springframework.web.socket.WebSocketSession {
        private final String id;
        private final List<String> sent = new ArrayList<>();
        private final java.util.Map<String, Object> attributes = new java.util.HashMap<>();
        private boolean closed;

        FakeSession(String id) {
            this.id = id;
        }

        List<String> sent() {
            return sent;
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public org.springframework.http.HttpHeaders getHandshakeHeaders() {
            return new org.springframework.http.HttpHeaders();
        }

        @Override
        public java.util.Map<String, Object> getAttributes() {
            return attributes;
        }

        @Override
        public java.security.Principal getPrincipal() {
            return null;
        }

        @Override
        public java.net.InetSocketAddress getLocalAddress() {
            return null;
        }

        @Override
        public java.net.InetSocketAddress getRemoteAddress() {
            return null;
        }

        @Override
        public String getAcceptedProtocol() {
            return null;
        }

        @Override
        public void setTextMessageSizeLimit(int messageSizeLimit) {
            // 替身不需要
        }

        @Override
        public int getTextMessageSizeLimit() {
            return 8192;
        }

        @Override
        public void setBinaryMessageSizeLimit(int messageSizeLimit) {
            // 替身不需要
        }

        @Override
        public int getBinaryMessageSizeLimit() {
            return 8192;
        }

        @Override
        public List<org.springframework.web.socket.WebSocketExtension> getExtensions() {
            return List.of();
        }

        @Override
        public void sendMessage(org.springframework.web.socket.WebSocketMessage<?> message) {
            sent.add(String.valueOf(message.getPayload()));
        }

        @Override
        public boolean isOpen() {
            return !closed;
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public void close(org.springframework.web.socket.CloseStatus status) {
            closed = true;
        }

        @Override
        public java.net.URI getUri() {
            return java.net.URI.create("ws://localhost/ws/plan/11?planId=11&lastSeq=0");
        }
    }
}
