package com.bank.cutplan.schedule.domain.service;

import com.bank.cutplan.schedule.domain.model.CriticalPathResult;
import com.bank.cutplan.schedule.domain.model.DeadlineWarning;
import com.bank.cutplan.task.domain.model.Task;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 截止日期三级预警计算（需求 V2.0 · 4.24）。
 *
 * <p>纯函数，只读任务与关键路径结果，不改任何状态、不产生领域事件。
 * 时差取自 S-02 的 {@link CriticalPathResult}，这里不重算（重算会出现两套口径）。
 */
public final class DeadlineWarningCalculator {

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    private DeadlineWarningCalculator() {
    }

    /**
     * 计算单个任务的三级预警。
     *
     * @param task          任务
     * @param cutoverFinish 投产窗口结束（可为 null 表示未设窗口）
     * @param criticalPath  关键路径分析结果（可为 null 或空结果）
     * @param zone          展示时区
     * @return 预警清单；按级别声明顺序返回，无预警为空清单
     */
    public static List<DeadlineWarning> evaluate(Task task, Instant cutoverFinish,
                                                 CriticalPathResult criticalPath, ZoneId zone) {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(zone, "zone");
        long taskPk = task.id() == null ? 0L : task.id();
        List<DeadlineWarning> out = new ArrayList<>();

        CriticalPathResult.TaskFloat tf = criticalPath == null ? null : criticalPath.tasks().get(taskPk);
        Instant plannedFinish = task.planTime() == null ? null : task.planTime().finish();
        // 「最早可完成」优先取关键路径的 EF（与排程同一次计算），没有时退回计划完成时间
        Instant earliestFinish = tf != null && tf.earlyFinish() != null ? tf.earlyFinish() : plannedFinish;

        if (earliestFinish != null && task.deadline() != null
            && earliestFinish.isAfter(task.deadline())) {
            long diff = Duration.between(task.deadline(), earliestFinish).toMinutes();
            out.add(new DeadlineWarning(taskPk, DeadlineWarning.Level.DEADLINE_EXCEEDED,
                "最早可完成 " + fmt(earliestFinish, zone) + "，晚于截止 " + fmt(task.deadline(), zone)
                    + "，差 " + diff + " 分钟", diff));
        }
        if (earliestFinish != null && cutoverFinish != null && earliestFinish.isAfter(cutoverFinish)) {
            long diff = Duration.between(cutoverFinish, earliestFinish).toMinutes();
            out.add(new DeadlineWarning(taskPk, DeadlineWarning.Level.CUTOVER_EXCEEDED,
                "最早可完成 " + fmt(earliestFinish, zone) + "，晚于投产窗口 "
                    + fmt(cutoverFinish, zone) + "，差 " + diff + " 分钟", diff));
        }
        if (tf != null && tf.totalFloatMinutes() <= 0) {
            String msg = tf.totalFloatMinutes() == 0
                ? "总时差 0 分钟，已无缓冲"
                : "总时差 " + tf.totalFloatMinutes() + " 分钟，排程不可行";
            out.add(new DeadlineWarning(taskPk, DeadlineWarning.Level.FLOAT_EXHAUSTED,
                msg, tf.totalFloatMinutes()));
        }
        return out;
    }

    private static String fmt(Instant instant, ZoneId zone) {
        return HH_MM.format(instant.atZone(zone));
    }
}
