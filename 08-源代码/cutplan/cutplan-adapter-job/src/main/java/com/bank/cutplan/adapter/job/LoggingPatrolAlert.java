package com.bank.cutplan.adapter.job;

import com.bank.cutplan.patrol.domain.PatrolAlert;
import com.bank.cutplan.patrol.domain.model.PatrolFinding;
import com.bank.cutplan.patrol.domain.model.PatrolReport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 巡检告警的本地实现（T-S4-08）：打错误日志。
 *
 * <p>用 ERROR 级别而不是 WARN：巡检只在「库里确实有对不上的数据」或「编号/出箱已经危险」
 * 时才喊，这种问题不会自己好，需要人处理。级别低了会被日志采集规则过滤掉，
 * 变成「巡检跑了但没人知道」。
 */
@Component
public class LoggingPatrolAlert implements PatrolAlert {

    private static final Logger log = LoggerFactory.getLogger(LoggingPatrolAlert.class);

    @Override
    public void raise(PatrolReport report) {
        log.error("日巡检发现 {} 处问题（计划 {} 个，任务 {} 行）",
            report.findings().size(), report.planCount(), report.taskCount());
        for (PatrolFinding finding : report.findings()) {
            log.error("巡检问题[{}] 计划={} {}", finding.type(),
                finding.planId() == null ? "-" : finding.planId(), finding.detail());
        }
    }
}