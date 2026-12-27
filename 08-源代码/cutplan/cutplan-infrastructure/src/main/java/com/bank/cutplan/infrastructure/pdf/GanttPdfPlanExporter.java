package com.bank.cutplan.infrastructure.pdf;

import com.bank.cutplan.io.domain.repository.PlanPdfExporter;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.schedule.domain.service.CalendarCalculator;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 甘特图 PDF 导出端口实现（需求 4.21.3）：把领域任务翻译成 {@link GanttPdfModel} 再交给渲染器。
 *
 * <p>口径（与甘特视图、报告同向）：
 * <ul>
 *   <li>非活动任务（4.23）不出行——它不占排程、工期按 0 计，画出来会被误读成里程碑；</li>
 *   <li>未排期（{@code planTime} 为空）不出行——没有起止就没法画条；</li>
 *   <li>行序按 WBS 码（{@code WbsCode} 自带按段数值比较，父先于子）；</li>
 *   <li>时间轴取本次所有行的 [最早开始, 最晚完成]，按计划时区对齐到整天；
 *       全是里程碑（起止相同）时右边界取次日的 00:00，保证时间轴非空；</li>
 *   <li>截止日期（deadline）本片不画——渲染模型里没有这一列，随 S-24c 之后的缺口登记。</li>
 * </ul>
 */
public class GanttPdfPlanExporter implements PlanPdfExporter {

    /** 与工作日历默认时区同源（计划时区在日历表里，甘特/报告当前都用默认时区）。 */
    static final ZoneId ZONE = CalendarCalculator.DEFAULT_ZONE;

    private final GanttPdfRenderer renderer;
    private final int pageDays;

    public GanttPdfPlanExporter() {
        this(new GanttPdfRenderer(), GanttPdfRenderer.DEFAULT_PAGE_DAYS);
    }

    public GanttPdfPlanExporter(GanttPdfRenderer renderer, int pageDays) {
        this.renderer = renderer;
        this.pageDays = pageDays;
    }

    @Override
    public byte[] exportPdf(Plan plan, List<Task> tasks,
                            List<TaskRepository.ScheduleDerived> derived) {
        Map<Long, Boolean> critical = new HashMap<>();
        if (derived != null) {
            for (TaskRepository.ScheduleDerived d : derived) {
                critical.put(d.taskPk(), d.critical());
            }
        }
        List<Task> drawable = drawableTasks(tasks);
        drawable.sort(Comparator.comparing(Task::wbsCode));

        List<GanttPdfModel.GanttPdfRow> rows = new ArrayList<>(drawable.size());
        Instant min = null;
        Instant max = null;
        int criticalCount = 0;
        for (Task task : drawable) {
            boolean isCritical = Boolean.TRUE.equals(critical.get(task.id()));
            criticalCount += isCritical ? 1 : 0;
            rows.add(toRow(task, isCritical));
            TimeRange range = task.planTime();
            min = min == null || range.start().isBefore(min) ? range.start() : min;
            max = max == null || range.finish().isAfter(max) ? range.finish() : max;
        }

        LocalDateTime windowStart = min.atZone(ZONE).toLocalDate().atStartOfDay();
        LocalDate endDay = max.atZone(ZONE).toLocalDate();
        LocalDateTime windowEnd = endDay.plusDays(1).atStartOfDay();
        String subtitle = "计划编号 " + plan.planCode() + " ｜ 任务 " + rows.size()
            + " 项（关键路径 " + criticalCount + " 项） ｜ 时间轴 " + windowStart.toLocalDate()
            + " ~ " + endDay;
        GanttPdfModel model = new GanttPdfModel(plan.planName(), subtitle,
            new GanttPdfModel.PdfWindow(windowStart, windowEnd), rows, List.of());
        return renderer.render(model, pageDays);
    }

    /** 只保留可画的任务：活动、且有三段时间（未排期画不出条）。 */
    private static List<Task> drawableTasks(List<Task> tasks) {
        List<Task> drawable = new ArrayList<>();
        if (tasks != null) {
            for (Task task : tasks) {
                TimeRange range = task.planTime();
                if (task.active() && range != null && range.start() != null
                    && range.finish() != null) {
                    drawable.add(task);
                }
            }
        }
        if (drawable.isEmpty()) {
            throw new BusinessException(ErrorCode.E10001, "计划没有已排期的任务，无法导出 PDF");
        }
        return drawable;
    }

    private static GanttPdfModel.GanttPdfRow toRow(Task task, boolean critical) {
        TimeRange range = task.planTime();
        return new GanttPdfModel.GanttPdfRow(task.wbsCode().value(), task.name(),
            local(range.start()), local(range.finish()),
            task.duration() == null ? 0L : task.duration().minutes(),
            task.progress(), critical);
    }

    private static LocalDateTime local(Instant instant) {
        return instant.atZone(ZONE).toLocalDateTime();
    }
}
