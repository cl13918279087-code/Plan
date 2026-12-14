package com.bank.cutplan.adapter.web.ws;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * 计划事件总线（T-S3-11，设计 §7.4 / §9.6）。
 *
 * <p>只做三件事：分配序号、留最近若干条以便补发、把事件推给本计划的在线会话。
 *
 * <p>为什么保留环形缓冲而不是「断了就整页刷新」：整页刷新会让正在拖拽的人
 * 丢掉现场（一次重拉几千行 + 重算布局）。缓冲 500 条覆盖正常几十秒的抖动，
 * 只有真的离开太久（超过 500 条事件）才退化成整页重拉。这是设计 §9.6 第 4 条的
 * 「补不到则整页刷新」，不是「一律刷新」。
 *
 * <p>序号用 {@code AtomicLong} 而不加锁：并发发布时只要求「每条事件有唯一且
 * 递增的序号」，不要求「先到的事件序号一定更小」——前端按 seq 丢弃乱序，
 * 所以严格全序不是正确性前提，只是可读性偏好。
 */
@Component
public class PlanEventBus {

    /** 每个计划保留的事件条数（设计 §7.4：500 条）。 */
    public static final int BUFFER_SIZE = 500;

    private final Map<Long, PlanStream> streams = new ConcurrentHashMap<>();
    private final Clock clock;

    public PlanEventBus() {
        this(Clock.systemUTC());
    }

    /** 测试可注入固定时钟，避免断言里出现「当前时间」这种不稳定值。 */
    public PlanEventBus(Clock clock) {
        this.clock = clock;
    }

    /**
     * 发布一条事件并推给在线会话。
     *
     * @return 分配好序号的事件；调用方一般不用它，测试与日志会用
     */
    public PlanEvent publish(long planId, String type, Map<String, Object> payload) {
        PlanStream stream = streams.computeIfAbsent(planId, key -> new PlanStream());
        return stream.publish(type, planId, payload, clock.instant());
    }

    /**
     * 订阅：返回当前序号与补发列表。
     *
     * <p>补发结果为空列表表示「不需要补」；返回 {@code null} 表示断档太远，
     * 调用方应下发 RESYNC 让前端整页重拉。
     */
    public Resume resume(long planId, long lastSeq) {
        PlanStream stream = streams.get(planId);
        if (stream == null) {
            // 该计划还没产生过事件：没有断档问题，什么都不用补
            return new Resume(0L, List.of());
        }
        return stream.resume(lastSeq);
    }

    /** 运行中订阅新会话；返回后调用方应立即下发补发或 RESYNC。 */
    public PlanSession join(long planId, org.springframework.web.socket.WebSocketSession raw,
                            String userId) {
        PlanStream stream = streams.computeIfAbsent(planId, key -> new PlanStream());
        PlanSession session = new PlanSession(raw, planId, userId);
        stream.subscribers.add(session);
        return session;
    }

    /** 注销会话；重复注销不报错（正常断开与异常断开都会调一次）。 */
    public void leave(long planId, PlanSession session) {
        PlanStream stream = streams.get(planId);
        if (stream != null) {
            stream.subscribers.remove(session);
        }
    }

    /** 在线会话数（运维排查用；测试也用它确认注册/注销没漏）。 */
    public int subscriberCount(long planId) {
        PlanStream stream = streams.get(planId);
        return stream == null ? 0 : stream.subscribers.size();
    }

    /** 当前最大序号；计划没事件时为 0。 */
    public long currentSeq(long planId) {
        PlanStream stream = streams.get(planId);
        return stream == null ? 0L : stream.seq.get();
    }

    /**
     * 订阅结果：{@code replay == null} 表示断档，需整页重拉。
     *
     * @param currentSeq 服务端当前最大序号
     * @param replay     需要补发的事件（按 seq 升序）
     */
    public record Resume(long currentSeq, List<PlanEvent> replay) {

        public boolean needsResync() {
            return replay == null;
        }
    }

    /** 单个计划的事件流与订阅者。 */
    private static final class PlanStream {
        private final AtomicLong seq = new AtomicLong();
        private final Deque<PlanEvent> buffer = new ArrayDeque<>(BUFFER_SIZE);
        /** 会话集合用并发 Set：推送时一边遍历一边有人断开是常态。 */
        private final java.util.Set<PlanSession> subscribers =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

        PlanEvent publish(String type, long planId, Map<String, Object> payload,
                          java.time.Instant at) {
            long next = seq.incrementAndGet();
            PlanEvent event = PlanEvent.of(type, planId, next, payload, at);
            synchronized (buffer) {
                if (buffer.size() >= BUFFER_SIZE) {
                    // 淘汰最旧的一条：能被补发的前提是「断线时间不长」，
                    // 留更久的缓冲只会占内存而不会让人少刷新一次
                    buffer.removeFirst();
                }
                buffer.addLast(event);
            }
            String text = WsJson.write(event.toWire());
            for (PlanSession session : subscribers) {
                session.send(text);
            }
            return event;
        }

        Resume resume(long lastSeq) {
            List<PlanEvent> snapshot;
            synchronized (buffer) {
                snapshot = new ArrayList<>(buffer);
            }
            long current = seq.get();
            // 缓冲区最小序号已经大于 lastSeq+1：断档补不齐，必须整页重拉
            if (!snapshot.isEmpty() && snapshot.get(0).seq() > lastSeq + 1) {
                return new Resume(current, null);
            }
            if (snapshot.isEmpty() && lastSeq > 0) {
                // 有条目被淘汰到空（理论只在 BUFFER_SIZE 被改小后出现）
                return new Resume(current, null);
            }
            return new Resume(current, PlanEvent.after(snapshot, lastSeq));
        }
    }
}