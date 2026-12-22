package com.bank.cutplan.integration.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 推送回执（T-S5-01）。
 *
 * <p>两个工厂方法各自封死一条语义，不允许调用方自己填 flag：
 *
 * <ul>
 *   <li>{@code accepted(messageId)}：成功必须有对端消息号，否则事后无法用消息号去查投递结果；</li>
 *   <li>{@code rejected(reason)}：失败**不能**带消息号（对端根本没给），
 *       但必须有原因——没有原因的失败无法区分「对端拒收」与「网络断了」。</li>
 * </ul>
 */
@DisplayName("PushReceipt")
class PushReceiptTest {

    @Test
    @DisplayName("受理成功：accepted 为真、带回消息号、无失败原因")
    void acceptedCarriesMessageId() {
        PushReceipt receipt = PushReceipt.accepted("MSG-20261222-001");

        assertThat(receipt.accepted()).isTrue();
        assertThat(receipt.messageId()).isEqualTo("MSG-20261222-001");
        assertThat(receipt.reason()).isNull();
    }

    @Test
    @DisplayName("被拒：accepted 为假、消息号为 null（对端没给）、原因必须带")
    void rejectedCarriesReasonOnly() {
        PushReceipt receipt = PushReceipt.rejected("模板编码不存在");

        assertThat(receipt.accepted()).isFalse();
        assertThat(receipt.messageId()).isNull();
        assertThat(receipt.reason()).isEqualTo("模板编码不存在");
    }

    @Test
    @DisplayName("按值判等：同内容回执相等（重试去重与对账都靠这个）")
    void equalityIsByValue() {
        assertThat(PushReceipt.accepted("MSG-1")).isEqualTo(PushReceipt.accepted("MSG-1"));
        assertThat(PushReceipt.accepted("MSG-1")).isNotEqualTo(PushReceipt.accepted("MSG-2"));
        assertThat(PushReceipt.rejected("超时")).isNotEqualTo(PushReceipt.accepted("MSG-1"));
    }
}