package com.bank.cutplan.patrol.domain;

import com.bank.cutplan.patrol.domain.model.PatrolReport;

/**
 * 巡检告警出口（T-S4-08）。
 *
 * <p>巡检只负责「发现」，怎么喊人是运维设施的事：本地是先打错误日志，
 * 接上监控后换成推送告警，巡检本身不用改一行。
 */
public interface PatrolAlert {

    void raise(PatrolReport report);
}