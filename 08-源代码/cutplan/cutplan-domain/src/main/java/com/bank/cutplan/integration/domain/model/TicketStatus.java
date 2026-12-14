package com.bank.cutplan.integration.domain.model;

/**
 * 变更单状态（T-S5-01）。
 *
 * <p>只映射本系统关心的几态，不照抄对端全量状态机：
 * 对端加一个"待归档"之类的中间态时，我们不会被拖着一改再改。
 */
public enum TicketStatus {

    /** 草稿。 */
    DRAFT,

    /** 审批中。 */
    APPROVING,

    /** 已批准（可排期）。 */
    APPROVED,

    /** 已排期。 */
    SCHEDULED,

    /** 实施中。 */
    IN_PROGRESS,

    /** 已完成（可回写）。 */
    COMPLETED,

    /** 已取消。 */
    CANCELLED,

    /** 已驳回。 */
    REJECTED;

    /** 是否还能改排期：只有草稿、审批中、已批准三态允许。 */
    public boolean schedulable() {
        return this == DRAFT || this == APPROVING || this == APPROVED;
    }
}