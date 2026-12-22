package com.bank.cutplan.integration.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 变更单回写（T-S5-01）。
 *
 * <p>两个必填项各对着一次真实事故：
 *
 * <ul>
 *   <li>没有 {@code ticketNo}，写回的内容不知道该落在哪张单上；</li>
 *   <li>没有 {@code idempotencyKey}，网络超时后重试会生成**两条「实施完成」记录**，
 *       对端台账上同一张单被完成两次。</li>
 * </ul>
 *
 * <p>注意本类与 R-01（台账 3.13）的关系：整条变更单对接链登记为「预留接口，未启用」。
 * 本片仍补测，理由是回写幂等键这一条属于**不可回退的外部副作用**，
 * 与是否上线无关。
 */
@DisplayName("TicketWriteBack")
class TicketWriteBackTest {

    private static TicketWriteBack writeBack(String ticketNo, String idempotencyKey) {
        return new TicketWriteBack(ticketNo, TicketStatus.COMPLETED,
            LocalDateTime.of(2026, 12, 22, 22, 0),
            LocalDateTime.of(2026, 12, 22, 23, 30),
            "实施完成", idempotencyKey);
    }

    @Test
    @DisplayName("正常构造：六个字段原样带回")
    void constructs() {
        TicketWriteBack back = writeBack("CHG-20261222-001", "CHG-20261222-001:done");

        assertThat(back.ticketNo()).isEqualTo("CHG-20261222-001");
        assertThat(back.status()).isEqualTo(TicketStatus.COMPLETED);
        assertThat(back.actualStart()).isEqualTo(LocalDateTime.of(2026, 12, 22, 22, 0));
        assertThat(back.actualFinish()).isEqualTo(LocalDateTime.of(2026, 12, 22, 23, 30));
        assertThat(back.remark()).isEqualTo("实施完成");
        assertThat(back.idempotencyKey()).isEqualTo("CHG-20261222-001:done");
    }

    @Test
    @DisplayName("变更单号为空或空白：拒——回写内容不知道该落在哪张单上")
    void rejectsBlankTicketNo() {
        assertThatThrownBy(() -> writeBack(null, "key"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("ticketNo");
        assertThatThrownBy(() -> writeBack("  ", "key"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("ticketNo");
    }

    @Test
    @DisplayName("幂等键为空或空白：拒——没有它，一次超时重试就会在对端留下两条「实施完成」")
    void rejectsBlankIdempotencyKey() {
        assertThatThrownBy(() -> writeBack("CHG-1", null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("idempotencyKey");
        assertThatThrownBy(() -> writeBack("CHG-1", "   "))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("idempotencyKey");
    }

    @Test
    @DisplayName("实际时间与结论可以为空：实施失败时对端只需要结论里的原因")
    void optionalFieldsMayBeNull() {
        TicketWriteBack failed = new TicketWriteBack("CHG-20261222-002", TicketStatus.REJECTED,
            null, null, "回退失败，已人工介入", "CHG-20261222-002:failed");

        assertThat(failed.actualStart()).isNull();
        assertThat(failed.actualFinish()).isNull();
        assertThat(failed.remark()).contains("回退失败");
    }
}