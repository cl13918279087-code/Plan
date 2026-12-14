package com.bank.cutplan.integration.domain.repository;

import com.bank.cutplan.integration.domain.model.ChangeTicket;
import com.bank.cutplan.integration.domain.model.TicketWriteBack;
import java.util.Optional;

/**
 * 变更单系统防腐层端口（T-S5-01）。
 *
 * <p>接口用本系统的语言（{@link ChangeTicket}）而不是对端报文：
 * 对端改字段、改鉴权、改分页都在实现里消化，用例层不感知。
 *
 * <p>实现约定：**网络类异常必须翻译成 {@code BusinessException(E10006)}**，
 * 不把 {@code IOException} 漏到用例层——否则错误码会变成 E10005（系统繁忙），
 * 前端就没法提示"是变更单系统不可用"。
 */
public interface ChangeTicketGateway {

    /** 按单号取变更单；对端明确返回不存在时给空。 */
    Optional<ChangeTicket> fetch(String ticketNo);

    /** 回写实施结果；实现必须保证幂等键生效。 */
    void writeBack(TicketWriteBack writeBack);
}