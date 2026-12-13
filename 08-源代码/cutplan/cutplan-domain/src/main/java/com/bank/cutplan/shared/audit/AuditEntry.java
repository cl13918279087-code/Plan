package com.bank.cutplan.shared.audit;

import java.util.Map;

/**
 * 一条审计记录（T-S2-10）。
 *
 * <p>审计表是只追加的（DDL 上挂了触发器禁止 UPDATE/DELETE），
 * 所以一条记录必须自说自话：谁、什么时候、对哪个计划、做了什么、结果如何。
 *
 * <p>{@code beforeData}/{@code afterData} 存的是结构化数据而不是一句人话：
 * 「把 3 个任务的计划时间往后挪了 30 分钟」解释不了「凭什么」，
 * 而 {@code {"taskPk":123,"field":"plan_start","before":"..."}} 可以逐条核对。
 *
 * @param planId     相关计划；与计划无关的操作为 null
 * @param action     动作
 * @param targetType 目标类型（如 {@code CHANGE_SET}）
 * @param targetId   目标标识
 * @param beforeData 变更前的数据
 * @param afterData  变更后的数据
 * @param operatorId 操作人
 * @param result     结果：{@code SUCCESS} / {@code FAIL}
 */
public record AuditEntry(
    Long planId,
    AuditAction action,
    String targetType,
    String targetId,
    Map<String, Object> beforeData,
    Map<String, Object> afterData,
    long operatorId,
    String result
) {

    /** 结果：成功。 */
    public static final String RESULT_SUCCESS = "SUCCESS";

    /** 结果：失败。 */
    public static final String RESULT_FAIL = "FAIL";

    public AuditEntry {
        if (action == null) {
            throw new IllegalArgumentException("审计动作不能为空");
        }
        if (operatorId <= 0) {
            throw new IllegalArgumentException("审计必须有操作人：" + operatorId);
        }
        if (!RESULT_SUCCESS.equals(result) && !RESULT_FAIL.equals(result)) {
            throw new IllegalArgumentException("审计结果只能是 SUCCESS 或 FAIL：" + result);
        }
        beforeData = beforeData == null ? Map.of() : Map.copyOf(beforeData);
        afterData = afterData == null ? Map.of() : Map.copyOf(afterData);
    }
}
