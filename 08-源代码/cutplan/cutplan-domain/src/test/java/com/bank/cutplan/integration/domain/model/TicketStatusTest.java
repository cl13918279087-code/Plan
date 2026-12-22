package com.bank.cutplan.integration.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 变更单状态的映射口径（T-S5-01）。
 *
 * <p>只映射排期关心的子集，不照抄对端全量状态机。风险点只有一个但很致命：
 * {@link #schedulable()} 一旦放宽，就会把**已驳回或已取消**的单排进割接计划，
 * 现场按排期动了生产，事后追溯才发现单子早就废了。
 *
 * <p>枚举名同时是对端报文里的取值（{@code HttpChangeTicketGateway} 用 {@code valueOf} 解析），
 * 所以名字也是契约。
 */
@DisplayName("TicketStatus")
class TicketStatusTest {

    @Test
    @DisplayName("八个状态齐全，名字与对端报文取值一致（网关按 valueOf 解析）")
    void allStatusesPresent() {
        assertThat(TicketStatus.values()).hasSize(8)
            .containsExactly(TicketStatus.DRAFT, TicketStatus.APPROVING, TicketStatus.APPROVED,
                TicketStatus.SCHEDULED, TicketStatus.IN_PROGRESS, TicketStatus.COMPLETED,
                TicketStatus.CANCELLED, TicketStatus.REJECTED);
    }

    @Test
    @DisplayName("只有草稿/审批中/已批准三态可排期")
    void onlyThreeStatusesAreSchedulable() {
        assertThat(TicketStatus.DRAFT.schedulable()).isTrue();
        assertThat(TicketStatus.APPROVING.schedulable()).isTrue();
        assertThat(TicketStatus.APPROVED.schedulable()).isTrue();
    }

    @Test
    @DisplayName("已排期及之后、以及取消/驳回都不可再排——放宽这一条就会把废单排进计划")
    void laterAndTerminalStatusesAreNotSchedulable() {
        assertThat(TicketStatus.SCHEDULED.schedulable()).isFalse();
        assertThat(TicketStatus.IN_PROGRESS.schedulable()).isFalse();
        assertThat(TicketStatus.COMPLETED.schedulable()).isFalse();
        assertThat(TicketStatus.CANCELLED.schedulable()).isFalse();
        assertThat(TicketStatus.REJECTED.schedulable()).isFalse();
    }

    @Test
    @DisplayName("可排期集合就是这三种，新增状态默认落不可排期（宁拒不放过）")
    void schedulableSetIsExactlyThree() {
        assertThat(Arrays.stream(TicketStatus.values()).filter(TicketStatus::schedulable))
            .containsExactly(TicketStatus.DRAFT, TicketStatus.APPROVING, TicketStatus.APPROVED);
    }

    @Test
    @DisplayName("变更单的可排期判断按状态透传，状态为 null 时不可排期")
    void changeTicketDelegatesSchedulable() {
        ChangeTicket approved = new ChangeTicket("CHG-20261222-001", "割接", TicketStatus.APPROVED,
            null, null, "10001", "D-IT-01");
        ChangeTicket rejected = new ChangeTicket("CHG-20261222-002", "割接", TicketStatus.REJECTED,
            null, null, "10001", "D-IT-01");
        ChangeTicket unknown = new ChangeTicket("CHG-20261222-003", "割接", null,
            null, null, "10001", "D-IT-01");

        assertThat(approved.schedulable()).isTrue();
        assertThat(rejected.schedulable()).isFalse();
        // 对端没给状态时按不可排期处理：不知道就别排
        assertThat(unknown.schedulable()).isFalse();
    }

    @Test
    @DisplayName("变更单号必填：空号既查不到也对不上台账")
    void changeTicketRequiresNo() {
        assertThat(org.assertj.core.api.Assertions.catchThrowable(
                () -> new ChangeTicket("  ", "割接", TicketStatus.APPROVED, null, null, "10001",
                    "D-IT-01")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("ticketNo");
    }
}
