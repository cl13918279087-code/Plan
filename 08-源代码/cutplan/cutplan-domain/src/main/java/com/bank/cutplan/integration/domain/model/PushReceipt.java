package com.bank.cutplan.integration.domain.model;

/**
 * 推送回执（T-S5-01）。
 *
 * @param messageId 对端消息 id；异步通道（短信/邮件）后续靠它查投递结果
 * @param accepted  是否受理；受理不等于送达
 * @param reason    未受理原因
 */
public record PushReceipt(String messageId, boolean accepted, String reason) {

    /** 受理成功。 */
    public static PushReceipt accepted(String messageId) {
        return new PushReceipt(messageId, true, null);
    }

    /** 受理失败。 */
    public static PushReceipt rejected(String reason) {
        return new PushReceipt(null, false, reason);
    }
}