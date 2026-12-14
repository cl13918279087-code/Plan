package com.bank.cutplan.integration.domain.model;

import java.time.LocalDateTime;

/**
 * 变更单回写（T-S5-01）：本系统实施完成后把实际时间与结论推回对端。
 *
 * <p>{@code idempotencyKey} 必须带：网络超时后我们会重试，对端如果没有幂等键，
 * 一次超时就可能生成两条"实施完成"记录。
 *
 * @param ticketNo       变更单号
 * @param status         回写状态
 * @param actualStart    实际开始
 * @param actualFinish   实际完成
 * @param remark         实施结论
 * @param idempotencyKey 幂等键（同一结论重试时保持不变）
 */
public record TicketWriteBack(String ticketNo, TicketStatus status, LocalDateTime actualStart,
                              LocalDateTime actualFinish, String remark,
                              String idempotencyKey) {

    public TicketWriteBack {
        if (ticketNo == null || ticketNo.isBlank()) {
            throw new IllegalArgumentException("ticketNo 不能为空");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("idempotencyKey 不能为空");
        }
    }
}