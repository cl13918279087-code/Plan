package com.bank.cutplan.adapter.job;

import com.bank.cutplan.application.patrol.PatrolService;
import com.bank.cutplan.patrol.domain.PatrolAlert;
import com.bank.cutplan.patrol.domain.model.PatrolReport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 日巡检任务（T-S4-08）：每天凌晨全库比对一次结构与编号。
 *
 * <p>为什么放在凌晨：全库扫描在业务时段跑会跟甘特查询抢连接。巡检的价值是「一天内
 * 发现」，不是「实时发现」；真正即时的护栏是写入路径上的版本检查与编排器重排。
 *
 * <p>单实例语义：多实例部署时每个实例都会跑一遍，巡检是只读的，重复执行只浪费一点
 * CPU，不会产生重复告警之外的副作用。要避免重复告警，后续接入分布式调度即可，
 * 这里不引入锁——锁会成为新的单点。
 */
@Component
public class PatrolJob {

    private static final Logger log = LoggerFactory.getLogger(PatrolJob.class);

    private final PatrolService patrolService;
    private final PatrolAlert alert;

    public PatrolJob(PatrolService patrolService, PatrolAlert alert) {
        this.patrolService = patrolService;
        this.alert = alert;
    }

    /** 每天 02:30 跑一次；cron 与阈值都可在 application.yml 覆盖。 */
    @Scheduled(cron = "${cutplan.patrol.cron:0 30 2 * * *}")
    public void runDaily() {
        PatrolReport report = patrolService.inspect();
        if (report.healthy()) {
            log.info("日巡检通过：计划 {} 个，任务 {} 行", report.planCount(), report.taskCount());
            return;
        }
        // 巡检本身异常（库连不上、SQL 报错）不吞：抛出去让调度框架记录失败，
        // 与「巡检通过」区分开——静默返回空报告会被误读成一切正常
        alert.raise(report);
    }
}