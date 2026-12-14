package com.bank.cutplan.schedule.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 基线领域规则（T-S4-06）。
 *
 * <p>盯住三条：同一计划只能有一条生效基线、撤销必须留理由、空快照不予发布。
 * 这三条一旦松了，基线对比结果就会悄悄变成「永远零偏差」或「不知道该信谁」。
 */
class BaselineTest {

    private static final Instant NOW = Instant.parse("2026-12-14T02:00:00Z");

    @Test
    @DisplayName("发布后状态为生效中，序号与任务数按传入值")
    void publishKeepsActiveStatus() {
        Baseline baseline = Baseline.publish(1024L, 3, "{\"tasks\":[]}", 5, 1001L, NOW);

        assertThat(baseline.isActive()).isTrue();
        assertThat(baseline.status()).isEqualTo(Baseline.STATUS_ACTIVE);
        assertThat(baseline.baselineNo()).isEqualTo(3);
        assertThat(baseline.taskCount()).isEqualTo(5);
        assertThat(baseline.publishedBy()).isEqualTo(1001L);
        assertThat(baseline.revokedBy()).isNull();
    }

    @Test
    @DisplayName("空快照不予发布：空基线比出来永远是零偏差")
    void emptySnapshotRejected() {
        assertThatThrownBy(() -> Baseline.publish(1024L, 1, "  ", 3, 1001L, NOW))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("快照");
    }

    @Test
    @DisplayName("零任务不予发布")
    void zeroTaskRejected() {
        assertThatThrownBy(() -> Baseline.publish(1024L, 1, "{}", 0, 1001L, NOW))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("任务");
    }

    @Test
    @DisplayName("撤销后状态变为已撤销，并保留撤销人与理由")
    void revokeKeepsAuditTrail() {
        Baseline baseline = Baseline.publish(1024L, 1, "{}", 2, 1001L, NOW)
            .revoke(1002L, NOW, "需求变更");

        assertThat(baseline.isActive()).isFalse();
        assertThat(baseline.status()).isEqualTo(Baseline.STATUS_REVOKED);
        assertThat(baseline.revokedBy()).isEqualTo(1002L);
        assertThat(baseline.revokeReason()).isEqualTo("需求变更");
    }

    @Test
    @DisplayName("撤销理由必填：库里有 CHECK 约束，领域先挡住")
    void revokeRequiresReason() {
        Baseline baseline = Baseline.publish(1024L, 1, "{}", 2, 1001L, NOW);

        assertThatThrownBy(() -> baseline.revoke(1002L, NOW, " "))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("理由");
    }

    @Test
    @DisplayName("已撤销的基线不能再撤销一次")
    void revokedBaselineCannotBeRevokedAgain() {
        Baseline baseline = Baseline.publish(1024L, 1, "{}", 2, 1001L, NOW)
            .revoke(1002L, NOW, "需求变更");

        assertThatThrownBy(() -> baseline.revoke(1003L, NOW, "再撤一次"))
            .isInstanceOf(IllegalStateException.class);
    }
}
