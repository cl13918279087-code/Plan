package com.bank.cutplan.plan.domain;

import com.bank.cutplan.schedule.domain.service.WorkingTimeCalculator;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 模板骨架「按新窗口推算时间」内核（需求 4.22，S-20b3b2a）。
 *
 * <p>套用模板建计划时，模板只带相对量（工期、依赖、FS lag），绝对时点必须由<b>新计划窗口
 * 起点</b>重新推算——把来源计划的时间带过来，得到的就是一份「时间全错但看不出错」的计划。
 *
 * <p>本类只做<b>纯领域推算</b>：不落库、不取号、不碰约束/锁定/人工时间（模板骨架里本来就没有
 * 这些字段，见 {@link TemplateStructure}）。推算口径与 {@code Scheduler} 正推一致的部分：
 * <ul>
 *   <li>根任务起点 = 窗口起点（先 {@code alignStart} 对齐到可工作时刻）；</li>
 *   <li>后继起点 = 各前置「完成时刻 + lag」的最大值；
 *       负 lag 退化为「不早于前置开始」（同 Scheduler 负 lag 夹取口径）；</li>
 *   <li>完成时刻 = 起点累加<b>工作日历</b>上的工期（跨夜/周末/节假日自动跳过）；</li>
 *   <li>里程碑工期 0，起止相等；</li>
 *   <li><b>汇总任务的工期不吃骨架里存的值</b>（G-91-1）：平台口径（I-6，见
 *       {@code DurationAggregator}）是「汇总工期是子任务读时派生，不是存储事实」，
 *       骨架里带的 {@code durationMinutes} 只是来源计划当年的存量缓存——来源计划是
 *       界面建的时候汇总任务的存量工期为 0，套用后汇总条会缩成一个点、盖不住子任务。
 *       故这里按子孙叶子的工期之和重算汇总工期，里程碑按 0 计。</li>
 * </ul>
 *
 * <p>刻意<b>不</b>假设模板任务表按拓扑序排列（{@code TemplateStructure.of} 按现有任务顺序导出，
 * 来源计划的排序与依赖方向无必然关系），用「迭代松弛到不动点」求解最长链。
 */
public final class TemplateWindowProjector {

    private TemplateWindowProjector() {
    }

    /**
     * 推算每个模板任务在新窗口下的计划时间窗。
     *
     * @param structure    已通过 {@link TemplateStructure#validate()} 的骨架
     * @param projectStart 新计划窗口起点（不得为 null）
     * @param clock        工作日历时钟（新计划的日历：含新计划的节假日）
     * @param calendarId   任务绑定的日历 id；null 表示用时钟的默认（fallback）日历
     * @return {@code ref → 时间窗}（按任务输入顺序返回不可变视图的拷贝）
     * @throws BusinessException {@code E30509} 骨架存在依赖环（validate 已拦，属防御）
     */
    public static Map<String, TimeRange> project(TemplateStructure structure, Instant projectStart,
                                                 WorkingTimeCalculator clock, Long calendarId) {
        Objects.requireNonNull(structure, "structure");
        Objects.requireNonNull(projectStart, "projectStart");
        Objects.requireNonNull(clock, "clock");
        List<TemplateStructure.TemplateTask> tasks = structure.tasks;
        List<TemplateStructure.TemplateDependency> deps =
            structure.dependencies == null ? List.of() : structure.dependencies;

        Map<String, Integer> durations = effectiveDurations(tasks);
        Map<String, Instant> start = new HashMap<>();
        Map<String, Instant> finish = new HashMap<>();
        // 松弛上限：无环图上最长链最多 n 轮收敛，多跑一轮用来发现「还在变」= 有环。
        int maxRounds = tasks.size() + 1;
        for (int round = 0; round < maxRounds; round++) {
            boolean changed = false;
            for (TemplateStructure.TemplateTask t : tasks) {
                Instant best = earliestCandidate(t, deps, start, finish, clock, calendarId,
                    projectStart);
                Instant aligned = clock.alignStart(best, calendarId);
                Instant done = clock.addWorking(aligned,
                    Duration.ofMinutes(durations.getOrDefault(t.ref, durationOf(t))), calendarId);
                if (!aligned.equals(start.get(t.ref)) || !done.equals(finish.get(t.ref))) {
                    start.put(t.ref, aligned);
                    finish.put(t.ref, done);
                    changed = true;
                }
            }
            if (!changed) {
                return toRanges(tasks, start, finish);
            }
        }
        // 可达性说明：TemplateStructure.checkDependencies 已拒绝环，骨架又只能由
        // TemplateStructure.of / codec 解析产生（两者都调 validate），正常运行到不了这里。
        // 若将来放开「手改 JSON 直接入库」或 validate 去掉环检查，必须回来补环用例。
        throw new BusinessException(ErrorCode.E30509, "模板骨架依赖存在环，无法推算时间");
    }

    private static int durationOf(TemplateStructure.TemplateTask t) {
        // 停用任务按零工期（G-93-1）：需求 4.23 口径，停用后不参与正推/关键路径/进度汇总，
        // 落地后是零长节点（与里程碑同为 start==finish）。
        return t.milestone || !t.isActive() ? 0 : t.durationMinutes;
    }

    /**
     * 每个节点的<b>有效工期</b>：有子节点的按「子节点有效工期之和」（与 {@code DurationAggregator}
     * 同口径，自底向上），里程碑恒 0，叶子取骨架里带的工期。
     *
     * <p>父链环已被 {@link TemplateStructure#validate()} 拒绝，下面算深度时的长度上界纯属防御
     * （真出现环时不会死循环，最坏把该节点当叶子取自身工期）。
     */
    private static Map<String, Integer> effectiveDurations(
        List<TemplateStructure.TemplateTask> tasks) {
        Map<String, TemplateStructure.TemplateTask> byRef = new HashMap<>();
        for (TemplateStructure.TemplateTask t : tasks) {
            byRef.put(t.ref, t);
        }
        Map<String, List<TemplateStructure.TemplateTask>> children = new HashMap<>();
        for (TemplateStructure.TemplateTask t : tasks) {
            if (t.parentRef != null) {
                children.computeIfAbsent(t.parentRef, k -> new ArrayList<>()).add(t);
            }
        }
        Map<String, Integer> depth = new HashMap<>();
        List<TemplateStructure.TemplateTask> ordered = new ArrayList<>(tasks);
        for (TemplateStructure.TemplateTask t : tasks) {
            int d = 0;
            String cursor = t.parentRef;
            while (cursor != null && d <= tasks.size()) {
                d++;
                TemplateStructure.TemplateTask p = byRef.get(cursor);
                cursor = p == null ? null : p.parentRef;
            }
            depth.put(t.ref, d);
        }
        // 深度大的（子孙）先算，父层拿到的必是已算好的子层有效工期。
        ordered.sort(Comparator.comparingInt((TemplateStructure.TemplateTask t) ->
            depth.get(t.ref)).reversed());
        Map<String, Integer> memo = new LinkedHashMap<>();
        for (TemplateStructure.TemplateTask t : ordered) {
            List<TemplateStructure.TemplateTask> kids = children.get(t.ref);
            int value;
            if (t.milestone || !t.isActive()) {
                // 停用节点自身零工期，且对父层的贡献也是 0（不占工期、不进加权分母）
                value = 0;
            } else if (kids == null || kids.isEmpty()) {
                value = t.durationMinutes;
            } else {
                int sum = 0;
                for (TemplateStructure.TemplateTask k : kids) {
                    sum += memo.getOrDefault(k.ref, 0);
                }
                value = sum;
            }
            memo.put(t.ref, value);
        }
        return memo;
    }

    private static Instant earliestCandidate(TemplateStructure.TemplateTask t,
                                             List<TemplateStructure.TemplateDependency> deps,
                                             Map<String, Instant> start,
                                             Map<String, Instant> finish,
                                             WorkingTimeCalculator clock, Long calendarId,
                                             Instant projectStart) {
        Instant best = projectStart;
        for (TemplateStructure.TemplateDependency d : deps) {
            if (!t.ref.equals(d.toRef)) {
                continue;
            }
            Instant predStart = start.get(d.fromRef);
            Instant predFinish = finish.get(d.fromRef);
            if (predStart == null || predFinish == null) {
                continue;
            }
            Instant candidate = d.lagMinutes >= 0
                ? clock.addWorking(predFinish, Duration.ofMinutes(d.lagMinutes), calendarId)
                : predStart;
            if (candidate.isAfter(best)) {
                best = candidate;
            }
        }
        return best;
    }

    private static Map<String, TimeRange> toRanges(List<TemplateStructure.TemplateTask> tasks,
                                                   Map<String, Instant> start,
                                                   Map<String, Instant> finish) {
        Map<String, TimeRange> out = new java.util.LinkedHashMap<>();
        for (TemplateStructure.TemplateTask t : tasks) {
            out.put(t.ref, TimeRange.of(start.get(t.ref), finish.get(t.ref)));
        }
        return out;
    }
}
