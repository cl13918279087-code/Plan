package com.bank.cutplan.schedule.domain.service;

import com.bank.cutplan.schedule.domain.model.BaselineDiff;
import com.bank.cutplan.schedule.domain.model.BaselineDiff.Deviation;
import com.bank.cutplan.schedule.domain.model.BaselineDiff.Kind;
import com.bank.cutplan.schedule.domain.model.BaselineDiff.Summary;
import com.bank.cutplan.schedule.domain.model.BaselineDiff.TaskDeviation;
import com.bank.cutplan.schedule.domain.model.BaselineDiff.Window;
import com.bank.cutplan.schedule.domain.model.BaselineSnapshotRow;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 基线对比算法（需求 V2.0 · 4.18.1~4.18.2 · F-4.18.1/F-4.18.2）。
 *
 * <p><b>自身偏差 vs 传导偏差的口径</b>（需求核心，改动会让追责结论整体翻案）：
 * <ul>
 *   <li>分解轴取<b>开始偏差</b>：任务没按时开工，要么是上游迟交，要么是自己改期；</li>
 *   <li>传导量 = 上游（直接前置）完成偏差的最大正值，且不超过本任务的开始偏差；</li>
 *   <li>自身量 = 开始偏差 − 传导量。上游没晚而本任务晚了，传导为 0、全部算自身；</li>
 *   <li>本任务比基线提前（负偏差）时传导记 0（传导不会把人往前推），提前量全部记自身；</li>
 *   <li>只看直接前置，不做跨级累加：多级链上每一级各自算一遍，A 晚了 30、B 因此晚 30、
 *       C 又因此晚 30，则 B 与 C 的传导各为 30，不会被重复累加进某一条的自身偏差。</li>
 * </ul>
 *
 * <p>上游任务若在基线或当前中缺排期（不可比），它对本任务的传导记 0：宁可少算传导、
 * 把差额留给自身栏，也不能拿 null 去比。这一取舍登记在切片文档。
 *
 * <p><b>不可比不报 0</b>：任一侧未排期（快照里时间写 null 或当前 {@code planTime} 为空）
 * 的任务，{@link Kind} 归为 {@code UNCOMPARABLE}、偏差整组为 null。
 *
 * <p>本类只读，不改 {@link Task}，也不落库。
 */
public final class BaselineDiffCalculator {

    /** 基线对比。 */
    public BaselineDiff calculate(Long baselineId, int baselineNo,
                                  List<BaselineSnapshotRow> snapshot, List<Task> current,
                                  List<Dependency> dependencies) {
        Map<Long, BaselineSnapshotRow> baseByPk = new LinkedHashMap<>();
        for (BaselineSnapshotRow row : snapshot) {
            baseByPk.put(row.taskPk(), row);
        }
        Map<Long, Task> curByPk = new LinkedHashMap<>();
        for (Task task : current) {
            curByPk.put(task.id(), task);
        }

        Map<Long, Integer> finishDev = finishDeviations(baseByPk, curByPk);
        Map<Long, Set<Long>> preds = predecessors(dependencies);

        List<TaskDeviation> rows = new ArrayList<>();
        int comparable = 0;
        int added = 0;
        int removed = 0;
        int uncomparable = 0;
        int affected = 0;
        int propagatedTotal = 0;
        int selfTotal = 0;
        Integer projectStart = null;
        Integer projectFinish = null;

        for (BaselineSnapshotRow row : snapshot) {
            Task task = curByPk.get(row.taskPk());
            if (task == null) {
                rows.add(new TaskDeviation(row.taskPk(), row.wbsCode(), row.name(), Kind.REMOVED,
                    window(row.planStart(), row.planFinish(), row.durationMinutes()), null,
                    null));
                removed++;
                continue;
            }
            Integer startDev = minutesBetween(row.planStart(), start(task));
            Integer finDev = minutesBetween(row.planFinish(), finish(task));
            if (startDev == null || finDev == null) {
                rows.add(new TaskDeviation(row.taskPk(), row.wbsCode(), task.name(),
                    Kind.UNCOMPARABLE,
                    window(row.planStart(), row.planFinish(), row.durationMinutes()),
                    window(task), null));
                uncomparable++;
                continue;
            }
            int propagated = propagated(startDev, row.taskPk(), preds, finishDev);
            int self = startDev - propagated;
            Integer durationDev = durationDeviation(row.durationMinutes(), task);
            rows.add(new TaskDeviation(row.taskPk(), row.wbsCode(), task.name(), Kind.COMPARABLE,
                window(row.planStart(), row.planFinish(), row.durationMinutes()),
                window(task),
                new Deviation(startDev, finDev, durationDev, propagated, self)));
            comparable++;
            if (finDev > 0) {
                affected++;
            }
            if (startDev > 0) {
                propagatedTotal += propagated;
                selfTotal += self;
            }
            projectStart = projectStart == null ? startDev : Math.min(projectStart, startDev);
            projectFinish = projectFinish == null ? finDev : Math.max(projectFinish, finDev);
        }

        for (Task task : current) {
            if (baseByPk.containsKey(task.id())) {
                continue;
            }
            // 基线之后新建的任务：没有基线侧可比，单独计数而不是当成零偏差
            rows.add(new TaskDeviation(task.id(), task.wbsCode().value(), task.name(), Kind.ADDED,
                null, window(task), null));
            added++;
        }

        Summary summary = new Summary(comparable, added, removed, uncomparable, projectStart,
            projectFinish, affected, propagatedTotal, selfTotal);
        return new BaselineDiff(baselineId, baselineNo, rows, summary);
    }

    private static Map<Long, Integer> finishDeviations(Map<Long, BaselineSnapshotRow> baseByPk,
                                                       Map<Long, Task> curByPk) {
        Map<Long, Integer> out = new HashMap<>();
        for (BaselineSnapshotRow row : baseByPk.values()) {
            Task task = curByPk.get(row.taskPk());
            if (task == null) {
                continue;
            }
            Integer dev = minutesBetween(row.planFinish(), finish(task));
            if (dev != null) {
                out.put(row.taskPk(), dev);
            }
        }
        return out;
    }

    private static Map<Long, Set<Long>> predecessors(List<Dependency> dependencies) {
        Map<Long, Set<Long>> out = new HashMap<>();
        for (Dependency dep : dependencies) {
            out.computeIfAbsent(dep.successorId(), key -> new HashSet<>())
                .add(dep.predecessorId());
        }
        return out;
    }

    private static int propagated(int startDev, Long taskPk, Map<Long, Set<Long>> preds,
                                  Map<Long, Integer> finishDev) {
        if (startDev <= 0) {
            return 0;
        }
        int maxUpstream = 0;
        for (Long pred : preds.getOrDefault(taskPk, Set.of())) {
            Integer dev = finishDev.get(pred);
            if (dev != null && dev > maxUpstream) {
                maxUpstream = dev;
            }
        }
        return Math.min(startDev, maxUpstream);
    }

    private static Integer durationDeviation(int baselineMinutes, Task task) {
        int now = task.duration().minutes();
        return now - baselineMinutes;
    }

    private static Window window(Task task) {
        return window(start(task), finish(task), task.duration().minutes());
    }

    private static Window window(Instant start, Instant finish, int durationMinutes) {
        return new Window(start, finish, durationMinutes);
    }

    private static Instant start(Task task) {
        TimeRange range = task.planTime();
        return range == null ? null : range.start();
    }

    private static Instant finish(Task task) {
        TimeRange range = task.planTime();
        return range == null ? null : range.finish();
    }

    private static Integer minutesBetween(Instant baseline, Instant now) {
        if (baseline == null || now == null) {
            return null;
        }
        return (int) Duration.between(baseline, now).toMinutes();
    }
}
