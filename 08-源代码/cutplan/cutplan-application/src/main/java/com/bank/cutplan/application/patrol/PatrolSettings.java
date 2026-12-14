package com.bank.cutplan.application.patrol;

/**
 * 巡检阈值（T-S4-08）。
 *
 * <p>阈值做成配置而非常量：出箱积压的合理水位随投递频率变，
 * 编号序列的告警线与编号位宽（六位）绑定，换位宽时只改配置。
 *
 * @param outboxBacklogLimit 到期未投递消息数的告警线
 * @param sequenceWarnValue  编号序列告警线（默认 90 万，六位编号还剩 10 万）
 */
public record PatrolSettings(long outboxBacklogLimit, long sequenceWarnValue) {

    public static PatrolSettings defaults() {
        return new PatrolSettings(1_000, 900_000);
    }
}