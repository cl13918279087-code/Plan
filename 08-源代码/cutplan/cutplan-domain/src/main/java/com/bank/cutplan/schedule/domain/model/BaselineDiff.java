package com.bank.cutplan.schedule.domain.model;

import java.time.Instant;
import java.util.List;

/**
 * 基线对比结果（需求 V2.0 · 4.18.1~4.18.2）。
 *
 * <p>对比的语义是「基线下承诺了什么、现在排成了什么、差多少」：快照只读，
 * 当前计划是活数据，两者都取计划时间（planTime），不取实际时间。
 *
 * <p>偏差分为**自身偏差**与**传导偏差**：一条任务晚了 2 小时，可能是上游晚了 1.5 小时
 * 传下来的，只有 0.5 小时是自己的问题；不拆开报，追责与整改方向都会错。
 * 口径（{@link #propagatedMinutes()}）见 {@code BaselineDiffCalculator}。
 *
 * <p>无法比较的任务**不报 0**：{@link Deviation} 用可空整数，缺一侧排期或工期时整组为
 * {@code null}，{@link Kind} 标明原因——把未排期当零偏差是「看着没错、结论全错」的典型。
 */
public record BaselineDiff(Long baselineId, int baselineNo, List<TaskDeviation> tasks,
                           Summary summary) {

    public BaselineDiff {
        tasks = List.copyOf(tasks);
    }

    /** 对比行的类别。 */
    public enum Kind {
        /** 两侧都有排期，偏差可算。 */
        COMPARABLE,
        /** 基线之后新增的任务（基线里没有）。 */
        ADDED,
        /** 基线里有、当前已不存在。 */
        REMOVED,
        /** 两侧都有，但至少一侧未排期，偏差不可比。 */
        UNCOMPARABLE
    }

    /**
     * 单条任务对比行。
     *
     * @param taskPk    任务主键
     * @param wbsCode   WBS 编号（基线与当前取快照/当前计划里各自的值，便于对账）
     * @param name      任务名
     * @param kind      对比类别
     * @param baseline  基线侧窗口（REMOVED/ADDED 可能只有一侧）
     * @param current   当前侧窗口
     * @param deviation 偏差（仅 COMPARABLE 非空）
     */
    public record TaskDeviation(Long taskPk, String wbsCode, String name, Kind kind,
                                Window baseline, Window current, Deviation deviation) {
    }

    /**
     * 一侧的排期窗口。
     *
     * @param start           计划开始（未排期为 null）
     * @param finish          计划完成（未排期为 null）
     * @param durationMinutes 工期（分钟）
     */
    public record Window(Instant start, Instant finish, Integer durationMinutes) {
    }

    /**
     * 偏差明细（分钟，正数=比基线晚）。
     *
     * @param startMinutes      开始偏差
     * @param finishMinutes     完成偏差
     * @param durationMinutes   工期偏差
     * @param propagatedMinutes 开始偏差中由上游传导的部分（非负）
     * @param selfMinutes       开始偏差中属于自身的部分（可负）
     */
    public record Deviation(Integer startMinutes, Integer finishMinutes, Integer durationMinutes,
                            Integer propagatedMinutes, Integer selfMinutes) {
    }

    /**
     * 汇总。
     *
     * @param comparableCount              可比任务数
     * @param addedCount                   新增任务数
     * @param removedCount                 已删除任务数
     * @param uncomparableCount            不可比任务数（至少一侧未排期）
     * @param projectStartDeviationMinutes 项目开始偏差（可比任务开始偏差的最小值）
     * @param projectFinishDeviationMinutes 项目完成偏差（可比任务完成偏差的最大值）
     * @param affectedCount                受影响任务数（完成偏差为正）
     * @param propagatedMinutes            传导偏差合计（正偏差任务的传导部分之和）
     * @param selfMinutes                  自身偏差合计（正偏差任务的自身部分之和）
     */
    public record Summary(int comparableCount, int addedCount, int removedCount,
                          int uncomparableCount, Integer projectStartDeviationMinutes,
                          Integer projectFinishDeviationMinutes, int affectedCount,
                          int propagatedMinutes, int selfMinutes) {
    }
}
