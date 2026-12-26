package com.bank.cutplan.application.task;

import java.time.Instant;

/**
 * 实际时间命令（需求 4.14.2 / Q20，切片 S-15b）。
 *
 * <p>{@code START}/{@code FINISH} 是自动打点——时间取服务端时钟，请求里的
 * {@code actualStart}/{@code actualFinish} 忽略；{@code CORRECT} 是人工修正——
 * 两个时间都可为 null（清空该打点），{@code reason} 必填（领域层校验，E30227）。
 *
 * @param version     客户端读到的版本，乐观锁必填
 * @param kind        START 点开始 / FINISH 点完成 / CORRECT 人工修正
 * @param actualStart 修正后的实际开始（仅 CORRECT 用，null=清空）
 * @param actualFinish 修正后的实际完成（仅 CORRECT 用，null=清空）
 * @param reason      修正原因（仅 CORRECT 必填）
 */
public record ActualTimeCommand(
    int version,
    Kind kind,
    Instant actualStart,
    Instant actualFinish,
    String reason
) {
    /** 实际时间动作。 */
    public enum Kind {
        START,
        FINISH,
        CORRECT
    }
}
