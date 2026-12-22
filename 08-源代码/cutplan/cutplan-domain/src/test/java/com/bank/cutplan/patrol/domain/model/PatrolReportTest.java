package com.bank.cutplan.patrol.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 日巡检结果（T-S4-08）。
 *
 * <p>巡检报告是**半夜叫人的依据**，所以两条都要保：
 * <ul>
 *   <li>「健康」不能因为报告被裁剪而误判——发现列表必须不可被外部改动；</li>
 *   <li>报告要能回答「扫了多少」，扫描量为 0 也可能是库连错了，只回布尔值看不出来。</li>
 * </ul>
 *
 * <p>{@code detail} 一律写成运维照着就能查的中文句子（带编号与告警线），
 * 不用错误码：半夜被叫起来的人不该再翻一份码表。
 */
@DisplayName("PatrolReport / PatrolFinding")
class PatrolReportTest {

    private static final Instant NOW = Instant.parse("2026-12-23T01:00:00Z");

    @Test
    @DisplayName("无发现即健康；报告里同时带扫描量，扫描量为 0 不能被当成健康")
    void healthyWhenNoFindings() {
        PatrolReport empty = new PatrolReport(NOW, 3, 120, List.of());

        assertThat(empty.healthy()).isTrue();
        // 扫描量是判断「巡检真的跑起来了」的唯一依据
        assertThat(empty.planCount()).isEqualTo(3);
        assertThat(empty.taskCount()).isEqualTo(120);
        // 计划数为 0 时同样「健康」，但看扫描量就知道其实什么都没扫到
        assertThat(new PatrolReport(NOW, 0, 0, List.of()).healthy()).isTrue();
    }

    @Test
    @DisplayName("有发现即不健康，且按类别能数出来（运维要按类别分派）")
    void countsByType() {
        PatrolReport report = new PatrolReport(NOW, 1, 10, List.of(
            PatrolFinding.taskIdDuplicate("T-0007"),
            PatrolFinding.taskIdDuplicate("T-0008"),
            PatrolFinding.outboxBacklog(120, 100)));

        assertThat(report.healthy()).isFalse();
        assertThat(report.count(PatrolFindingType.TASK_ID_DUPLICATE)).isEqualTo(2);
        assertThat(report.count(PatrolFindingType.OUTBOX_BACKLOG)).isEqualTo(1);
        assertThat(report.count(PatrolFindingType.WBS_DRIFT)).isZero();
    }

    @Test
    @DisplayName("发现列表不可被外部改动：改原列表不能改掉已出的报告")
    void findingsAreDefensivelyCopied() {
        List<PatrolFinding> source = new ArrayList<>();
        source.add(PatrolFinding.sequenceExhaustion(999, 900));

        PatrolReport report = new PatrolReport(NOW, 1, 1, source);
        source.clear();

        assertThat(report.findings()).hasSize(1);
        assertThatThrownBy(() -> report.findings().add(null))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("发现文案带编号与告警线：运维照着就能查，不用翻错误码表")
    void findingDetailsAreActionable() {
        assertThat(PatrolFinding.taskIdDuplicate("T-0007").detail()).contains("T-0007");
        assertThat(PatrolFinding.taskIdDuplicate("T-0007").planId())
            .as("编号重复是跨计划的问题，不挂到单个计划上").isNull();

        assertThat(PatrolFinding.outboxBacklog(120, 100).detail())
            .contains("120").contains("100");
        assertThat(PatrolFinding.outboxBacklog(120, 100).type())
            .isEqualTo(PatrolFindingType.OUTBOX_BACKLOG);

        assertThat(PatrolFinding.sequenceExhaustion(999, 900).detail())
            .contains("999").contains("900");

        PatrolFinding drift = PatrolFinding.wbsDrift(7L, "任务 T-0003 的 WBS 应为 1.2，实际 1.3");
        assertThat(drift.type()).isEqualTo(PatrolFindingType.WBS_DRIFT);
        assertThat(drift.planId()).isEqualTo(7L);
        assertThat(drift.detail()).contains("T-0003");
    }
}