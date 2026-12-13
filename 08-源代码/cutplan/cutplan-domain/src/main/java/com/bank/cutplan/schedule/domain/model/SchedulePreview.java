package com.bank.cutplan.schedule.domain.model;

import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.ScheduleConflict;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.ScheduleWarning;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 一次重算预览的完整快照（T-S2-09）。
 *
 * <p>它是「预览 → 应用」之间唯一的信息载体，落在服务端令牌存储里，
 * 客户端只拿得到令牌和给人看的表格。
 *
 * <p>三个字段各自承担一件事，缺一不可：
 * <ul>
 *   <li>{@code items} —— 字段级新旧值，应用阶段据此写回，撤销阶段据此反向写回</li>
 *   <li>{@code baseVersions} —— 预览时刻各任务的版本快照，应用阶段逐条比对，
 *       任何一条对不上就是「计划已被他人修改」，必须整体失败（409）</li>
 *   <li>{@code conflicts} —— 算得出来但不能自动改的情况（锁定节点被上游挤掉）</li>
 * </ul>
 *
 * <p>为什么把版本快照放进预览而不是应用时再查：版本必须是「预览那一刻」的值。
 * 应用时再查只能拿到当前值，与预览值相同不代表预览期间没人动过。
 */
public record SchedulePreview(
    Long planId,
    ChangeCause cause,
    List<PreviewItem> items,
    List<ScheduleConflict> conflicts,
    List<ScheduleWarning> warnings,
    Map<Long, Integer> baseVersions,
    Instant createdAt
) {

    public SchedulePreview {
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(cause, "cause");
        items = List.copyOf(items);
        conflicts = List.copyOf(conflicts);
        warnings = List.copyOf(warnings);
        baseVersions = Map.copyOf(baseVersions);
        createdAt = createdAt == null ? Instant.now() : createdAt;
    }

    /**
     * 一条字段级变更。
     *
     * <p>{@code before}/{@code after} 用文本承载：时间用 ISO-8601 瞬时串，
     * 工期用分钟数字符串。与 {@link ChangeItem} 的取值口径保持一致，
     * 应用与撤销两个阶段才能共用同一套解析。
     */
    public record PreviewItem(Long taskPk, String taskId, ChangeField field,
                              String before, String after) {
    }

    /** 受影响的任务数（去重）。 */
    public int changedTaskCount() {
        return affectedTaskPks().size();
    }

    /** 涉及的任务主键，保持首次出现顺序。 */
    public List<Long> affectedTaskPks() {
        Set<Long> pks = new LinkedHashSet<>();
        for (PreviewItem item : items) {
            pks.add(item.taskPk());
        }
        return List.copyOf(pks);
    }

    /**
     * 工期净变化（分钟）。
     *
     * <p>只统计工期字段：开始/完成时刻的平移不改变总工期，
     * 把它们也算进去会得出「总工期变了」的错觉。
     */
    public long totalDurationDeltaMinutes() {
        long total = 0;
        for (PreviewItem item : items) {
            if (item.field() != ChangeField.DURATION_MINUTES) {
                continue;
            }
            long after = parseMinutes(item.after());
            long before = parseMinutes(item.before());
            total += after - before;
        }
        return total;
    }

    private static long parseMinutes(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0L;
        }
        return Long.parseLong(raw.trim());
    }
}
