package com.bank.cutplan.patrol.domain.model;

/** 巡检发现的问题类别（T-S4-08）。 */
public enum PatrolFindingType {

    /** WBS 编号与 parent_id + sort_no 推导结果不一致（I-10）。 */
    WBS_DRIFT,

    /** 同一编号在库里出现多次，业务核对时会认错行。 */
    TASK_ID_DUPLICATE,

    /** 出箱消息积压，下游长时间收不到变更。 */
    OUTBOX_BACKLOG,

    /** 编号序列接近上限，再跑下去新任务将发不出号。 */
    SEQUENCE_EXHAUSTION
}
