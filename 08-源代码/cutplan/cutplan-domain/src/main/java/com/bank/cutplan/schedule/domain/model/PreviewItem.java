package com.bank.cutplan.schedule.domain.model;

import java.util.Objects;

/**
 * 一条字段级变更（T-S2-09）。
 *
 * <p>重算预览与撤销预览共用这一种形态：两者都要回答「哪个任务的哪个字段、
 * 从什么值变成什么值」。分开定义两套只会让撤销逻辑再写一遍同样的解析。
 *
 * <p>{@code before}/{@code after} 用文本承载：时间用 ISO-8601 瞬时串，
 * 工期用分钟数字符串。三个字段类型不同但落同一列，类型语义由
 * {@link ChangeField} 保证，读写各在一处收口。
 *
 * <p>{@code before} 为 null 表示「此前没有这个值」——首次排程的任务没有计划时间，
 * 撤销要能回到「没有计划时间」，所以这个 null 必须一路保留，不能当空串处理。
 *
 * @param taskPk  任务主键
 * @param taskId  业务编号（展示用，六位数字）
 * @param field   变更字段
 * @param before  变更前的值；null 表示此前没有
 * @param after   变更后的值
 */
public record PreviewItem(
    Long taskPk,
    String taskId,
    ChangeField field,
    String before,
    String after
) {

    public PreviewItem {
        Objects.requireNonNull(taskPk, "taskPk");
        Objects.requireNonNull(field, "field");
    }
}
