package com.bank.cutplan.patrol.domain.model;

/**
 * 一条巡检发现（T-S4-08）。
 *
 * <p>{@code detail} 写成运维能直接照着查的中文句子，而不是错误码：巡检是给人看的，
 * 半夜被叫起来的人不该再去翻一份错误码表才知道该查什么。
 *
 * @param type   问题类别
 * @param planId 相关计划；与具体计划无关（如序列余量）时为 null
 * @param detail 中文说明，含定位所需的编号与期望值
 */
public record PatrolFinding(PatrolFindingType type, Long planId, String detail) {

    public static PatrolFinding wbsDrift(long planId, String detail) {
        return new PatrolFinding(PatrolFindingType.WBS_DRIFT, planId, detail);
    }

    public static PatrolFinding taskIdDuplicate(String taskId) {
        return new PatrolFinding(PatrolFindingType.TASK_ID_DUPLICATE, null,
            "任务编号 " + taskId + " 在库中出现多次");
    }

    public static PatrolFinding outboxBacklog(long pending, long limit) {
        return new PatrolFinding(PatrolFindingType.OUTBOX_BACKLOG, null,
            "出箱到期未投递 " + pending + " 条，超过告警线 " + limit + " 条");
    }

    public static PatrolFinding sequenceExhaustion(long current, long threshold) {
        return new PatrolFinding(PatrolFindingType.SEQUENCE_EXHAUSTION, null,
            "任务编号序列已用到 " + current + "，超过告警线 " + threshold);
    }
}