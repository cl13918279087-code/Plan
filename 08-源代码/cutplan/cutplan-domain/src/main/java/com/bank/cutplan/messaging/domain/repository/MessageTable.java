package com.bank.cutplan.messaging.domain.repository;

import com.bank.cutplan.messaging.domain.model.OutboxMessage;
import java.time.Instant;
import java.util.List;

/**
 * 本地消息表端口（T-S4-09，设计 §8.5）。
 *
 * <p>放在 domain 而不是 infrastructure（设计 §3.2 把 {@code LocalMessageTable}
 * 写在基础设施层，但那样业务服务就只能反向依赖基础设施，违反 L2 分层规则）：
 * 业务侧要「在业务事务内写消息」，就必须有一个内层的端口可依赖。
 *
 * <p>刻意不提供「更新任意字段」的方法：消息一经入队就只允许推进状态
 * （待投 → 已投 / 失败），能被改的只有重试次数与下次重试时间。
 */
public interface MessageTable {

    /**
     * 入队一条消息。
     *
     * <p>必须在业务事务内调用：入队与业务写库同生共死，
     * 否则会出现「业务已提交但消息丢了」的静默不一致。
     *
     * @param topic   主题
     * @param payload 消息正文（JSON 文本）
     * @return 消息 id
     */
    long enqueue(String topic, String payload);

    /**
     * 取一批待投递消息并对它们加行锁。
     *
     * <p>实现必须用 {@code FOR UPDATE SKIP LOCKED}：两个实例同时扫到同一批时，
     * 后到的一方直接跳过被锁的行，两边各投各的，不会重复消费。
     *
     * @param now   当前时间，只取已到重试时间的
     * @param limit 批量上限
     * @return 锁定的消息（顺序为 id 升序）
     */
    List<OutboxMessage> claimPending(Instant now, int limit);

    /** 标记投递成功。 */
    int markSent(long id);

    /**
     * 投递失败，改期重试。
     *
     * @param retryCount   累计重试次数
     * @param nextRetryAt  下次重试时间
     */
    int reschedule(long id, int retryCount, Instant nextRetryAt);

    /** 重试次数超限，标记为失败终态。 */
    int markFailed(long id, int retryCount);

    /** 统计到期未投递的消息数（巡检与告警用）。 */
    long countPending(Instant now);
}
