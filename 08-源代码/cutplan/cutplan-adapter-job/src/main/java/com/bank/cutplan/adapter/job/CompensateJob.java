package com.bank.cutplan.adapter.job;

import com.bank.cutplan.application.messaging.OutboxDispatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 出箱投递定时任务（T-S4-09，设计 §8.5：每 2 秒扫描一次）。
 *
 * <p>用 {@code fixedDelay} 而不是 {@code fixedRate}：固定频率在投递慢于扫描周期时
 * 会把任务堆在同一个线程后面，而出箱本来就没有秒级时效要求，
 * 「上一轮跑完再等 2 秒」更省资源也不会漏消息。
 *
 * <p>多实例部署时每个实例都会扫，重复消费由 {@code FOR UPDATE SKIP LOCKED} 兜底，
 * 这里不需要额外的分布式锁——加锁反而会引入「锁持有者宕机后消息卡住」的新问题。
 */
@Component
public class CompensateJob {

    private static final Logger log = LoggerFactory.getLogger(CompensateJob.class);

    private final OutboxDispatcher dispatcher;
    private final int batchSize;

    public CompensateJob(OutboxDispatcher dispatcher,
                         @Value("${cutplan.outbox.batch-size:100}") int batchSize) {
        this.dispatcher = dispatcher;
        this.batchSize = batchSize;
    }

    /** 扫描并投递一批待发消息。 */
    @Scheduled(fixedDelayString = "${cutplan.outbox.scan-interval-ms:2000}")
    public void dispatchOutbox() {
        OutboxDispatcher.DispatchReport report = dispatcher.dispatchBatch(batchSize);
        if (report.claimed() > 0) {
            log.info("出箱投递完成: 认领={} 成功={} 改期={} 失败={}",
                report.claimed(), report.sent(), report.rescheduled(), report.failed());
        }
    }
}
