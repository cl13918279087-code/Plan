package com.bank.cutplan.infrastructure.pdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

/**
 * 端口实现的口径：哪些行出行、行序、时间轴边界、空计划不产空壳。
 */
class GanttPdfPlanExporterTest {

    private final GanttPdfPlanExporter exporter = new GanttPdfPlanExporter();

    private static Plan plan() {
        return Plan.create("FANGAN-01", "应用版本投产计划", "B-8",
            TimeRange.of(Instant.parse("2026-03-01T16:00:00Z"),
                Instant.parse("2026-03-03T16:00:00Z")), 7L);
    }

    private static Task task(long pk, String wbs, String name, String start, String finish,
                             int durationMinutes) {
        Task task = Task.create(1L, TaskId.ofSequence(pk + 1), name, null,
            WbsCode.of(wbs), (int) pk);
        task.restoreIdentity(pk, 0);
        task.changeTime(TimeRange.of(Instant.parse(start), Instant.parse(finish)),
            ChangeCause.MANUAL, true);
        task.changeDuration(Duration.ofMinutes(durationMinutes), DurationUnit.MINUTE);
        return task;
    }

    private static String text(byte[] pdf) throws IOException {
        try (PDDocument doc = PDDocument.load(pdf)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            return stripper.getText(doc);
        }
    }

    @Test
    void should_order_rows_by_wbs_and_drop_inactive_and_unscheduled() throws IOException {
        Task late = task(1L, "1.2", "业务验证", "2026-03-02T06:00:00Z",
            "2026-03-02T09:00:00Z", 180);
        Task early = task(2L, "1.1", "核心系统切换", "2026-03-02T00:00:00Z",
            "2026-03-02T06:00:00Z", 360);
        Task stopped = task(3L, "1.3", "停用的回退方案", "2026-03-02T09:00:00Z",
            "2026-03-02T12:00:00Z", 180);
        stopped.deactivate();
        Task unscheduled = Task.create(1L, TaskId.ofSequence(9), "待排期任务", null,
            WbsCode.of("1.4"), 4);
        unscheduled.restoreIdentity(4L, 0);
        List<TaskRepository.ScheduleDerived> derived = List.of(
            new TaskRepository.ScheduleDerived(2L, true, 0),
            new TaskRepository.ScheduleDerived(1L, false, 180));

        byte[] pdf = exporter.exportPdf(plan(), List.of(late, stopped, early, unscheduled), derived);

        String body = text(pdf);
        assertThat(body).contains("应用版本投产计划", "任务 2 项（关键路径 1 项）");
        assertThat(body).contains("核心系统切换", "业务验证");
        assertThat(body).doesNotContain("停用的回退方案").doesNotContain("待排期任务");
        // WBS 1.1 排在 1.2 之前：核心系统切换在正文里先出现
        assertThat(body.indexOf("核心系统切换")).isLessThan(body.indexOf("业务验证"));
        // 时间轴对齐到整天：3-02 出现
        assertThat(body).contains("2026-03-02");
    }

    @Test
    void should_fail_when_no_drawable_task() {
        Task unscheduled = Task.create(1L, TaskId.ofSequence(9), "待排期任务", null,
            WbsCode.of("1.1"), 1);
        unscheduled.restoreIdentity(9L, 0);

        assertThatThrownBy(() -> exporter.exportPdf(plan(), List.of(unscheduled), List.of()))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("参数校验失败")
            .extracting(e -> ((BusinessException) e).renderMessage())
            .asString().contains("计划没有已排期的任务");
        assertThatThrownBy(() -> exporter.exportPdf(plan(), null, null))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    void should_still_render_milestone_only_plan() throws IOException {
        Task milestone = task(5L, "1.1", "投产指挥席就位", "2026-03-02T01:00:00Z",
            "2026-03-02T01:00:00Z", 0);

        byte[] pdf = exporter.exportPdf(plan(), List.of(milestone), List.of(
            new TaskRepository.ScheduleDerived(5L, true, 0)));

        String body = text(pdf);
        assertThat(body).contains("投产指挥席就位", "任务 1 项（关键路径 1 项）");
        assertThat(pdf).startsWith('%', 'P', 'D', 'F');
        try (PDDocument doc = PDDocument.load(pdf)) {
            assertThat(doc.getNumberOfPages()).isEqualTo(1);
        }
    }
}
