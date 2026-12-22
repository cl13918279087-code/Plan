package com.bank.cutplan.schedule.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 重算耗时指标（T-S2-05 附带）。
 *
 * <p>指标的唯一用途是**回答「这次重算为什么慢」**：闭包、拓扑、正推、落库四段分开记，
 * 慢在哪一段一眼能看出来。所以断言重点在两点：
 * <ul>
 *   <li>空值必须是全 0，不能是 -1 之类「哨兵」——聚合时会算进平均值；</li>
 *   <li>{@code describe()} 是给日志采集切分用的 {@code key=value}，键名不能顺手改。</li>
 * </ul>
 */
@DisplayName("ScheduleMetrics")
class ScheduleMetricsTest {

    @Test
    @DisplayName("empty 全为 0：聚合时不会被当成有效样本拉低平均值")
    void emptyIsAllZero() {
        ScheduleMetrics empty = ScheduleMetrics.empty();

        assertThat(empty.closureMs()).isZero();
        assertThat(empty.topoMs()).isZero();
        assertThat(empty.forwardMs()).isZero();
        assertThat(empty.serializeMs()).isZero();
        assertThat(empty.totalMs()).isZero();
    }

    @Test
    @DisplayName("describe 是 key=value 且五段齐全：日志侧按字段切直方图，键名与分段不能少")
    void describeIsParseable() {
        String line = new ScheduleMetrics(1, 2, 30, 4, 40).describe();

        assertThat(line).contains("closureMs=1");
        assertThat(line).contains("topoMs=2");
        assertThat(line).contains("forwardMs=30");
        assertThat(line).contains("serializeMs=4");
        assertThat(line).contains("totalMs=40");
        // 不含中文与空格分隔的句子：采集侧按空格切分才能拿到五组键值
        assertThat(line.split(" ")).hasSize(5);
        assertThat(line).matches("[a-zA-Z]+=[0-9]+( [a-zA-Z]+=[0-9]+)*");
    }

    @Test
    @DisplayName("record 判等：同值可比，重算结果便于按批次去重")
    void valueEquality() {
        assertThat(new ScheduleMetrics(1, 2, 3, 4, 5))
            .isEqualTo(new ScheduleMetrics(1, 2, 3, 4, 5))
            .hasSameHashCodeAs(new ScheduleMetrics(1, 2, 3, 4, 5))
            .isNotEqualTo(new ScheduleMetrics(1, 2, 3, 4, 6));
    }
}