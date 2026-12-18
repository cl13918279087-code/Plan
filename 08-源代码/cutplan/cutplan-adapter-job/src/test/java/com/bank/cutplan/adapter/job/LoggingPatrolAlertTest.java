package com.bank.cutplan.adapter.job;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bank.cutplan.patrol.domain.model.PatrolFinding;
import com.bank.cutplan.patrol.domain.model.PatrolReport;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * 巡检告警的本地实现（T-S4-08）。
 *
 * <p>这个类的全部产出就是日志，所以断言直接看日志事件：级别必须是 ERROR
 * （WARN 会被采集规则过滤，等于「巡检跑了但没人知道」），且明细里计划号缺失要写 `-`，
 * 不能输出 `null` —— 值班的人看到 `null` 会以为是程序 bug 而不是「计划已删除」。
 */
class LoggingPatrolAlertTest {

    private final LoggingPatrolAlert alert = new LoggingPatrolAlert();
    private ListAppender<ILoggingEvent> appender;
    private Logger logger;

    @BeforeEach
    void attachAppender() {
        logger = (Logger) LoggerFactory.getLogger(LoggingPatrolAlert.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        logger.detachAppender(appender);
    }

    @Test
    @DisplayName("有问题时按 ERROR 级别喊人：一条汇总 + 每处问题一条明细")
    void raisesErrorPerFinding() {
        PatrolReport report = new PatrolReport(Instant.now(), 2, 30, List.of(
            PatrolFinding.wbsDrift(7L, "任务 000002 的 WBS 为 1.5，应为 1.1"),
            PatrolFinding.wbsDrift(8L, "任务 000003 的 WBS 为 2.0，应为 1.1")));

        alert.raise(report);

        assertThat(appender.list).hasSize(3);
        assertThat(appender.list).allMatch(e -> e.getLevel() == Level.ERROR);
        assertThat(appender.list.get(0).getFormattedMessage())
            .contains("2 处问题").contains("计划 2 个").contains("任务 30 行");
        assertThat(appender.list.get(1).getFormattedMessage())
            .contains("计划=7").contains("000002");
        assertThat(appender.list.get(2).getFormattedMessage()).contains("计划=8");
    }

    @Test
    @DisplayName("计划号为空时写成 -，不打印 null")
    void rendersMissingPlanIdAsDash() {
        PatrolReport report = new PatrolReport(Instant.now(), 1, 5, List.of(
            PatrolFinding.taskIdDuplicate("000009")));

        alert.raise(report);

        assertThat(appender.list).hasSize(2);
        assertThat(appender.list.get(1).getFormattedMessage()).contains("计划=-");
        assertThat(appender.list.get(1).getFormattedMessage()).doesNotContain("null");
    }

    @Test
    @DisplayName("没有问题时只留一条汇总，不编造明细")
    void reportsOnlySummaryWhenNothingFound() {
        alert.raise(new PatrolReport(Instant.now(), 3, 120, List.of()));

        assertThat(appender.list).hasSize(1);
        assertThat(appender.list.get(0).getFormattedMessage()).contains("0 处问题");
    }
}
