package com.bank.cutplan.infrastructure.pdf;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * PDF 甘特图渲染模型（需求 4.21.3）：渲染器只吃这份中性数据，不依赖应用层/领域层对象。
 *
 * <p>时间全部为计划时区的本地时间（渲染器不做时区换算，换算由调用方完成）。</p>
 *
 * @param title    首行大标题（每页重复）
 * @param subtitle 次行副标题，可为空串（每页重复）
 * @param window   时间轴总窗口；渲染按此窗口做分页
 * @param rows     任务行（按调用方给定顺序，父先于子由调用方负责）
 * @param legend   图例项；为空则用内置三条（关键路径/普通任务/里程碑）
 */
public record GanttPdfModel(String title, String subtitle, PdfWindow window,
                            List<GanttPdfRow> rows, List<PdfLegendItem> legend) {

    public GanttPdfModel {
        Objects.requireNonNull(title, "title");
        subtitle = subtitle == null ? "" : subtitle;
        Objects.requireNonNull(window, "window");
        rows = rows == null ? List.of() : List.copyOf(rows);
        legend = legend == null ? List.of() : List.copyOf(legend);
        if (!window.end().isAfter(window.start())) {
            throw new IllegalArgumentException("窗口结束必须晚于开始：" + window.start() + " ~ " + window.end());
        }
    }

    /** 时间轴窗口 [start, end)。 */
    public record PdfWindow(LocalDateTime start, LocalDateTime end) {

        public PdfWindow {
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(end, "end");
        }
    }

    /**
     * 任务行。工期为 0 视为里程碑（画菱形）；{@code progressPercent} 夹到 0~100。
     *
     * @param start           计划开始
     * @param finish          计划完成
     * @param durationMinutes 工期（分钟）
     * @param progressPercent 进度百分比（0~100）
     * @param critical        是否关键路径
     */
    public record GanttPdfRow(String wbs, String name, LocalDateTime start, LocalDateTime finish,
                              long durationMinutes, int progressPercent, boolean critical) {

        public GanttPdfRow {
            wbs = wbs == null ? "" : wbs;
            name = name == null ? "" : name;
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(finish, "finish");
        }

        /** 里程碑：工期为零。 */
        public boolean milestone() {
            return durationMinutes == 0L;
        }

        /** 进度夹到 0~100，越界不抛（脏数据不该让整套导出失败）。 */
        public int clampedProgress() {
            return Math.max(0, Math.min(100, progressPercent));
        }
    }

    /** 图例项：颜色为 {@code RRGGBB} 十六进制。 */
    public record PdfLegendItem(String label, String colorHex) {

        public PdfLegendItem {
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(colorHex, "colorHex");
        }
    }
}
