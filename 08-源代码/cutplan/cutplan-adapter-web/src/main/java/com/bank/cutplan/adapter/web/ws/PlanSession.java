package com.bank.cutplan.adapter.web.ws;

import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * 一个在线浏览器会话（T-S3-11，设计 §7.4）。
 *
 * <p>推送失败只能记日志，不能往上抛：一个浏览器断线不该让别人的保存失败，
 * 也不该让这条事件的其他订阅者收不到——所以这里把发送做成「尽力而为」。
 *
 * <p>{@code synchronized (session)}：Spring 的 WebSocketSession 不是线程安全的，
 * 两个线程同时往同一会话写会抛 {@code TEXT_PARTIAL_WRITING}。
 * 加锁比给每个会话配队列简单，而单个会话的写耗时极短，不会成为瓶颈。
 */
public class PlanSession {

    private static final Logger LOG = LoggerFactory.getLogger(PlanSession.class);

    private final WebSocketSession session;
    private final long planId;
    private final String userId;

    public PlanSession(WebSocketSession session, long planId, String userId) {
        this.session = session;
        this.planId = planId;
        this.userId = userId;
    }

    public long planId() {
        return planId;
    }

    public String userId() {
        return userId;
    }

    public String sessionId() {
        return session.getId();
    }

    public boolean isOpen() {
        return session.isOpen();
    }

    /** 推送一条已序列化的报文。 */
    public void send(String text) {
        if (!session.isOpen()) {
            return;
        }
        try {
            synchronized (session) {
                session.sendMessage(new TextMessage(text));
            }
        } catch (IOException | IllegalStateException e) {
            // 对端已经断了（broken pipe）或会话正在关闭：交给 onClose 清理即可
            LOG.debug("推送失败，plan={} session={}：{}", planId, session.getId(), e.getMessage());
        }
    }
}
