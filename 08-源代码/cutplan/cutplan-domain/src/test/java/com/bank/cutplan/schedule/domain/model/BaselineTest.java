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

    @Test
    @DisplayName("从库还原：id 回填，其余字段原样带回，无撤销记录时四个撤销字段全为 null")
    void restoreCarriesEverything() {
        Baseline.Data data = new Baseline.Data(2048L, 7, "{\"tasks\":[1,2]}", 2,
            Baseline.STATUS_ACTIVE, 1001L, NOW);

        Baseline restored = Baseline.restore(88L, data, null);

        assertThat(restored.id()).isEqualTo(88L);
        assertThat(restored.planId()).isEqualTo(2048L);
        assertThat(restored.baselineNo()).isEqualTo(7);
        assertThat(restored.snapshot()).isEqualTo("{\"tasks\":[1,2]}");
        assertThat(restored.taskCount()).isEqualTo(2);
        assertThat(restored.publishedBy()).isEqualTo(1001L);
        assertThat(restored.publishedAt()).isEqualTo(NOW);
        // 未撤销：四个撤销字段必须都是 null，前端靠这个判断要不要显示「已撤销」菜
        assertThat(restored.isActive()).isTrue();
        assertThat(restored.revokedBy()).isNull();
        assertThat(restored.revokedAt()).isNull();
        assertThat(restored.revokeReason()).isNull();
    }

    @Test
    @DisplayName("从库还原已撤销基线：状态由撤销记录推导，不依赖 data.status 字段")
    void restoreRevokedDerivesStatusFromRevocation() {
        // data.status 仍是发布时的 ACTIVE：库里的历史行就该长这样
        Baseline.Data data = new Baseline.Data(2048L, 7, "{}", 1, Baseline.STATUS_ACTIVE,
            1001L, NOW);

        Baseline restored = Baseline.restore(88L, data,
            new Baseline.Revocation(1002L, NOW.plusSeconds(3600), "口径调整"));

        assertThat(restored.status()).isEqualTo(Baseline.STATUS_REVOKED);
        assertThat(restored.isActive()).isFalse();
        assertThat(restored.revokedBy()).isEqualTo(1002L);
        assertThat(restored.revokedAt()).isEqualTo(NOW.plusSeconds(3600));
        assertThat(restored.revokeReason()).isEqualTo("口径调整");
    }

    @Test
    @DisplayName("withId 回填主键：只换 id，数据与撤销记录不动，原对象不受影响")
    void withIdOnlyReplacesId() {
        Baseline published = Baseline.publish(1024L, 1, "{}", 2, 1001L, NOW)
            .revoke(1002L, NOW, "需求变更");

        Baseline saved = published.withId(99L);

        assertThat(saved.id()).isEqualTo(99L);
        assertThat(published.id()).isNull();
        assertThat(saved.planId()).isEqualTo(published.planId());
        assertThat(saved.revokeReason()).isEqualTo("需求变更");
        assertThat(saved.status()).isEqualTo(Baseline.STATUS_REVOKED);
    }

    @Test
    @DisplayName("相等性按主键：同一行两次还原相等，未落库的两条基线与任何已存基线都不等")
    void equalityIsById() {
        Baseline.Data data = new Baseline.Data(1024L, 1, "{}", 2, Baseline.STATUS_ACTIVE,
            1001L, NOW);
        Baseline left = Baseline.restore(5L, data, null);
        Baseline right = Baseline.restore(5L, data, null);
        Baseline other = Baseline.restore(6L, data, null);
        Baseline unsavedA = Baseline.publish(1024L, 1, "{}", 2, 1001L, NOW);
        Baseline unsavedB = Baseline.publish(1024L, 1, "{}", 2, 1001L, NOW);

        assertThat(left.equals(left)).isTrue();
        assertThat(left).isEqualTo(right).hasSameHashCodeAs(right);
        assertThat(left).isNotEqualTo(other);
        assertThat(left).isNotEqualTo(null);
        assertThat(left).isNotEqualTo("baseline");
        // 两条都还没落库（id 均 null）：按主键判等会认为相等——这里钉住这个已知行为，
        // 提醒调用方不要拿未落库对象做集合去重
        assertThat(unsavedA).isEqualTo(unsavedB);
    }
}
