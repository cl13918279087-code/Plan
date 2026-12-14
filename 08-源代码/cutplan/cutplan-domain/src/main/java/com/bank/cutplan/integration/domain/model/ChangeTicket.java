package com.bank.cutplan.integration.domain.model;

import java.time.LocalDateTime;

/**
 * 变更单（T-S5-01）：本系统只取排期需要的最小字段集。
 *
 * <p>做成 record 而不是"对端 DTO 直传"：对端报文随时会加字段、改嵌套，
 * 一旦让报文结构渗进用例层，改一次对端字段就要动业务代码。
 *
 * @param ticketNo      变更单号（对端唯一键）
 * @param title         标题
 * @param status        状态
 * @param plannedStart  计划开始（对端口径）
 * @param plannedFinish 计划完成（对端口径）
 * @param ownerNo       负责人工号
 * @param deptCode      申请部门编码
 */
public record ChangeTicket(String ticketNo, String title, TicketStatus status,
                           LocalDateTime plannedStart, LocalDateTime plannedFinish,
                           String ownerNo, String deptCode) {

    public ChangeTicket {
        if (ticketNo == null || ticketNo.isBlank()) {
            throw new IllegalArgumentException("ticketNo 不能为空");
        }
    }

    /** 是否允许在本系统排期。 */
    public boolean schedulable() {
        return status != null && status.schedulable();
    }
}