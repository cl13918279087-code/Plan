package com.bank.cutplan.application.integration;

import com.bank.cutplan.integration.domain.model.ChangeTicket;
import com.bank.cutplan.integration.domain.model.ExternalSystem;
import com.bank.cutplan.integration.domain.model.TicketStatus;
import com.bank.cutplan.integration.domain.model.TicketWriteBack;
import com.bank.cutplan.integration.domain.repository.ChangeTicketGateway;
import com.bank.cutplan.integration.domain.service.CircuitBreaker;
import com.bank.cutplan.integration.domain.service.ExternalCallGuard;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 变更单接入用例（T-S5-01）。
 *
 * <p>只做三件事：取单并判可排期、回写实施结果、把"对端返回了不可排期状态"翻译成业务错误。
 * 不做缓存——变更单状态由对端掌管，缓存一分钟就可能让用户排了一张刚被驳回的单。
 */
public class ExternalTicketService {

    private final ChangeTicketGateway gateway;
    private final ExternalCallGuard guard;

    public ExternalTicketService(ChangeTicketGateway gateway, CircuitBreaker breaker) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.guard = new ExternalCallGuard(Objects.requireNonNull(breaker, "breaker"));
    }

    /** 取一张可排期的变更单；不存在或状态不允许时抛业务异常。 */
    public ChangeTicket requireSchedulable(String ticketNo) {
        ChangeTicket ticket = guard.execute(ExternalSystem.CHANGE_TICKET,
            () -> gateway.fetch(ticketNo).orElseThrow(
                () -> new BusinessException(ErrorCode.E10001, "变更单不存在：" + ticketNo)));
        if (!ticket.schedulable()) {
            throw new BusinessException(ErrorCode.E10001,
                "变更单状态不允许排期：" + ticket.status());
        }
        return ticket;
    }

    /** 回写实施结果。 */
    public void writeBack(String ticketNo, LocalDateTime actualStart, LocalDateTime actualFinish,
                          String remark, String idempotencyKey) {
        TicketWriteBack writeBack = new TicketWriteBack(ticketNo, TicketStatus.COMPLETED,
            actualStart, actualFinish, remark, idempotencyKey);
        guard.execute(ExternalSystem.CHANGE_TICKET, () -> {
            gateway.writeBack(writeBack);
            return Boolean.TRUE;
        });
    }
}