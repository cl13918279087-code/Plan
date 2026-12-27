package com.bank.cutplan.infrastructure.pdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

class GanttPdfRendererTest {

    private static final LocalDateTime W0 = LocalDateTime.of(2026, 3, 2, 9, 0);

    private final GanttPdfRenderer renderer = new GanttPdfRenderer();

    private static GanttPdfModel.GanttPdfRow row(String wbs, String name, int startDay, int days,
                                                 int progress, boolean critical) {
        return new GanttPdfModel.GanttPdfRow(wbs, name, W0.plusDays(startDay),
                W0.plusDays(startDay + days), days * 1440L, progress, critical);
    }

    private static GanttPdfModel model(int windowDays, List<GanttPdfModel.GanttPdfRow> rows) {
        return new GanttPdfModel("投产分时计划 · 甘特图", "应用版本投产批次",
                new GanttPdfModel.PdfWindow(W0, W0.plusDays(windowDays)), rows, List.of());
    }

    private static String pageText(byte[] pdf, int pageNo) throws IOException {
        try (PDDocument doc = PDDocument.load(pdf)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            stripper.setStartPage(pageNo);
            stripper.setEndPage(pageNo);
            return stripper.getText(doc);
        }
    }

    @Test
    void should_render_single_page_with_embedded_chinese_font() throws IOException {
        byte[] pdf = renderer.render(model(10, List.of(
                row("1", "数据库割接", 0, 2, 60, true),
                row("2", "应用版本部署", 1, 3, 30, false),
                row("3", "投产验证", 4, 1, 0, false))));

        assertThat(pdf).startsWith('%', 'P', 'D', 'F');
        try (PDDocument doc = PDDocument.load(pdf)) {
            assertThat(doc.getNumberOfPages()).isEqualTo(1);
        }
        assertThat(pageText(pdf, 1)).contains("投产分时计划", "数据库割接", "应用版本部署", "任务名称", "图例：");
    }

    @Test
    void should_paginate_timeline_and_repeat_header_and_legend_on_every_page() throws IOException {
        GanttPdfModel model = new GanttPdfModel("投产分时计划 · 甘特图", "90 天窗口",
                new GanttPdfModel.PdfWindow(W0, W0.plusDays(90)),
                List.of(row("1", "长周期迁移", 0, 80, 10, true)), List.of());

        byte[] pdf = renderer.render(model, 30);

        try (PDDocument doc = PDDocument.load(pdf)) {
            assertThat(doc.getNumberOfPages()).isEqualTo(3);
        }
        for (int page = 1; page <= 3; page++) {
            assertThat(pageText(pdf, page))
                    .as("第 %d 页须重复表头与图例", page)
                    .contains("投产分时计划 · 甘特图", "任务名称", "图例：", "第 " + page + " / 3 页");
        }
        assertThat(pageText(pdf, 1)).contains("03-02 09:00");
        assertThat(pageText(pdf, 3)).contains("第 3 / 3 页");
    }

    @Test
    void should_wrap_rows_into_blocks_and_multiply_pages() throws IOException {
        List<GanttPdfModel.GanttPdfRow> rows = new ArrayList<>();
        for (int i = 1; i <= 33; i++) {
            rows.add(row(String.valueOf(i), "任务-" + i, 0, 1, 50, false));
        }

        byte[] pdf = renderer.render(model(10, rows));

        try (PDDocument doc = PDDocument.load(pdf)) {
            assertThat(doc.getNumberOfPages()).isEqualTo(2);
        }
        assertThat(pageText(pdf, 1)).contains("任务-1").doesNotContain("任务-33");
        assertThat(pageText(pdf, 2)).contains("任务-33", "第 2 / 2 页");
    }

    @Test
    void should_embed_truetype_subset_font_file() throws IOException {
        byte[] pdf = renderer.render(model(5, List.of(row("1", "中文任务", 0, 1, 0, false))));

        try (PDDocument doc = PDDocument.load(pdf)) {
            PDPage page = doc.getPage(0);
            COSName name = page.getResources().getFontNames().iterator().next();
            assertThat(page.getResources().getFont(name).getFontDescriptor().getFontFile2())
                    .as("中文字体必须内嵌（FontFile2），否则换机器导出方块字")
                    .isNotNull();
        }
    }

    @Test
    void should_fail_fast_when_no_chinese_font_available() {
        String saved = System.getProperty(GanttPdfFontProvider.FONT_PROPERTY);
        System.setProperty(GanttPdfFontProvider.FONT_PROPERTY, "/no/such/dir/missing.ttf");
        try {
            GanttPdfRenderer broken = new GanttPdfRenderer(
                    new GanttPdfFontProvider(List.of("/no/such/A.ttf", "/no/such/B.ttf")));
            assertThatThrownBy(() -> broken.render(model(5, List.of(row("1", "中文任务", 0, 1, 0, false)))))
                    .isInstanceOf(PdfFontUnavailableException.class)
                    .hasMessageContaining("/no/such/dir/missing.ttf")
                    .hasMessageContaining("/no/such/A.ttf")
                    .hasMessageContaining("CUTPLAN_PDF_FONT");
        } finally {
            if (saved == null) {
                System.clearProperty(GanttPdfFontProvider.FONT_PROPERTY);
            } else {
                System.setProperty(GanttPdfFontProvider.FONT_PROPERTY, saved);
            }
        }
    }

    @Test
    void should_render_milestone_and_unencodable_text_without_failing() throws IOException {
        List<GanttPdfModel.GanttPdfRow> rows = List.of(
                new GanttPdfModel.GanttPdfRow("1", "上车投产\uD83D\uDE80窗口", W0, W0, 0L, 150, true),
                new GanttPdfModel.GanttPdfRow("2", "一个特别特别特别特别特别特别特别特别特别特别长的任务名称", W0.plusDays(2),
                        W0.plusDays(4), 2880L, -5, false));

        byte[] pdf = renderer.render(model(5, rows));

        String text = pageText(pdf, 1);
        assertThat(text).contains("上车投产").doesNotContain("\uD83D\uDE80");
        assertThat(text).contains("..");
    }

    @Test
    void should_reject_non_positive_page_days() {
        GanttPdfModel model = model(5, List.of());
        assertThatThrownBy(() -> renderer.render(model, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("每页天数");
    }

    @Test
    void should_render_empty_plan_with_headers_only() throws IOException {
        byte[] pdf = renderer.render(model(5, List.of()));
        try (PDDocument doc = PDDocument.load(pdf)) {
            assertThat(doc.getNumberOfPages()).isEqualTo(1);
        }
        assertThat(pageText(pdf, 1)).contains("投产分时计划", "图例：", "关键路径");
    }
}
