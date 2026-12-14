package com.bank.cutplan.adapter.job;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.application.patrol.PatrolService;
import com.bank.cutplan.application.patrol.PatrolSettings;
import com.bank.cutplan.patrol.domain.PatrolAlert;
import com.bank.cutplan.patrol.domain.model.PatrolFinding;
import com.bank.cutplan.patrol.domain.model.PatrolReport;
import com.bank.cutplan.patrol.domain.service.WbsConsistencyChecker;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 日巡检任务（T-S4-08）。
 *
 * <p>只验「报告健康时静默、发现问题时一定喊人」这一个分支差异：
 * 巡检内容本身在 PatrolServiceTest 与 WbsConsistencyCheckerTest 里测，
 * 这里再搭一遍取数替身只是重复，不会多发现一个缺陷。
 */
class PatrolJobTest {

    @Test
    @DisplayName("巡检通过时不告警")
    void staysQuietWhenHealthy() {
        RecordingAlert alert = new RecordingAlert();
        PatrolReport healthy = new PatrolReport(Instant.now(), 3, 120, List.of());

        new PatrolJob(serviceReturning(healthy), alert).runDaily();

        assertThat(alert.reports).isEmpty();
    }

    @Test
    @DisplayName("发现问题时把完整报告交给告警出口")
    void raisesAlertWithFindings() {
        RecordingAlert alert = new RecordingAlert();
        PatrolReport broken = new PatrolReport(Instant.now(), 1, 2, List.of(
            PatrolFinding.wbsDrift(7L, "任务 000002 的 WBS 为 1.5，应为 1.1")));

        new PatrolJob(serviceReturning(broken), alert).runDaily();

        assertThat(alert.reports).hasSize(1);
        assertThat(alert.reports.get(0).findings()).hasSize(1);
    }

    /**
     * 用匿名子类顶掉巡检内容：本用例只关心「报告 → 是否告警」这一步，
     * 取数与校验由应用层/领域层测试负责。
     */
    private PatrolService serviceReturning(PatrolReport report) {
        return new PatrolService(null, null, null, new WbsConsistencyChecker(),
            PatrolSettings.defaults()) {
            @Override
            public PatrolReport inspect() {
                return report;
            }
        };
    }

    private static final class RecordingAlert implements PatrolAlert {

        private final java.util.List<PatrolReport> reports = new java.util.ArrayList<>();

        @Override
        public void raise(PatrolReport report) {
            reports.add(report);
        }
    }
}