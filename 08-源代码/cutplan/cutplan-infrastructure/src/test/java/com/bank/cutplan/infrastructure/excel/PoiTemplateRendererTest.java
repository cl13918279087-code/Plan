package com.bank.cutplan.infrastructure.excel;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.io.domain.model.CellType;
import com.bank.cutplan.io.domain.model.ExportColumn;
import com.bank.cutplan.io.domain.model.ExportRow;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导出渲染器（T-S4-02，设计 §5.9.2）。
 *
 * <p>盯住三个必须处理的细节：样式克隆、公式重算、编号按文本写。
 * 另外盯住模板本身不能被破坏——合并单元格、表头、冻结窗格都得留着。
 */
class PoiTemplateRendererTest {

    private final PoiTemplateRenderer renderer = new PoiTemplateRenderer();

    @Test
    @DisplayName("数据从锚点单元格开始写")
    void writesFromAnchor() throws IOException {
        byte[] out = renderer.render(request(template(), rows(3)));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(4).getCell(0).getStringCellValue()).isEqualTo("000001");
            assertThat(sheet.getRow(5).getCell(0).getStringCellValue()).isEqualTo("000002");
            assertThat(sheet.getRow(6).getCell(0).getStringCellValue()).isEqualTo("000003");
        }
    }

    @Test
    @DisplayName("1000 行样式不丢（边框跟着模板行走）")
    void keepsStyleForThousandRows() throws IOException {
        byte[] out = renderer.render(request(template(), rows(1000)));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            Sheet sheet = wb.getSheetAt(0);
            Row last = sheet.getRow(4 + 999);
            assertThat(last).isNotNull();
            XSSFCellStyle style = (XSSFCellStyle) last.getCell(0).getCellStyle();
            assertThat(style.getBorderBottom()).isEqualTo(BorderStyle.THIN);
            assertThat(style.getBorderTop()).isEqualTo(BorderStyle.THIN);
        }
    }

    @Test
    @DisplayName("公式列自动重算：写公式并置 forceFormulaRecalculation")
    void forcesFormulaRecalculation() throws IOException {
        byte[] out = renderer.render(request(template(), rows(2)));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            assertThat(wb.getForceFormulaRecalculation()).isTrue();
            Cell formulaCell = wb.getSheetAt(0).getRow(4).getCell(3);
            assertThat(formulaCell.getCellType().name()).isEqualTo("FORMULA");
            assertThat(formulaCell.getCellFormula()).contains("SUM");
        }
    }

    @Test
    @DisplayName("编号按文本写：000123 不会被 Excel 显示成 123")
    void keepsLeadingZeros() throws IOException {
        List<ExportRow> data = new ArrayList<>();
        data.add(row(Map.of("task_id", "000123", "name", "割接窗口", "plan_start",
            LocalDate.of(2026, 12, 20), "duration", "2.5d")));

        byte[] out = renderer.render(request(template(), data));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            Cell cell = wb.getSheetAt(0).getRow(4).getCell(0);
            assertThat(cell.getCellType().name()).isEqualTo("STRING");
            assertThat(cell.getStringCellValue()).isEqualTo("000123");
            // 单元格格式是文本（@），Excel 打开也不会把它当数字
            assertThat(cell.getCellStyle().getDataFormatString()).isEqualTo("@");
        }
    }

    @Test
    @DisplayName("模板本身不破坏：合并单元格、表头、冻结窗格都在")
    void keepsTemplateStructure() throws IOException {
        byte[] out = renderer.render(request(template(), rows(2)));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getNumMergedRegions()).isEqualTo(1);
            assertThat(sheet.getRow(3).getCell(0).getStringCellValue()).isEqualTo("编号");
            assertThat(sheet.getPaneInformation()).isNotNull();
        }
    }

    @Test
    @DisplayName("空字段留空单元格，不写 0")
    void blankValueStaysBlank() throws IOException {
        List<ExportRow> data = new ArrayList<>();
        data.add(new ExportRow(new LinkedHashMap<>(Map.of("task_id", "000001"))));

        byte[] out = renderer.render(request(template(), data));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            Cell cell = wb.getSheetAt(0).getRow(4).getCell(1);
            assertThat(cell.getCellType().name()).isEqualTo("BLANK");
        }
    }

    @Test
    @DisplayName("日期列按日期格式写出来")
    void writesDateColumn() throws IOException {
        List<ExportRow> data = new ArrayList<>();
        data.add(row(Map.of("task_id", "000001", "name", "割接窗口", "plan_start",
            LocalDate.of(2026, 12, 20), "duration", "2.5d")));

        byte[] out = renderer.render(request(template(), data));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            Cell cell = wb.getSheetAt(0).getRow(4).getCell(2);
            assertThat(cell.getCellStyle().getDataFormatString()).contains("yyyy");
        }
    }

    @Test
    @DisplayName("分时时间列写出到分钟，不丢 20:00（D-27 回归）")
    void writesDateTimeColumn() throws IOException {
        List<ExportRow> data = new ArrayList<>();
        data.add(row(Map.of("task_id", "000001", "name", "割接窗口", "plan_start",
            LocalDateTime.of(2026, 12, 20, 20, 30), "duration", "1h")));

        byte[] out = renderer.render(request(template(), data));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            Cell cell = wb.getSheetAt(0).getRow(4).getCell(2);
            // 格式必须带时分：写成 yyyy-mm-dd 的话 20:30 会显示成 2026-12-20，
            // 业务方改完再导回就全落到零点
            assertThat(cell.getCellStyle().getDataFormatString()).contains("hh:mm");
            assertThat(cell.getLocalDateTimeCellValue())
                .isEqualTo(LocalDateTime.of(2026, 12, 20, 20, 30));
        }
    }

    // ---------- 测试脚手架 ----------

    private static RenderRequest request(byte[] template, List<ExportRow> rows) {
        List<ExportColumn> columns = List.of(
            new ExportColumn(0, "task_id", CellType.TEXT),
            new ExportColumn(1, "name", CellType.TEXT),
            new ExportColumn(2, "plan_start", CellType.DATETIME),
            new ExportColumn(3, "duration", CellType.FORMULA));
        return new RenderRequest(template, "A5", 4, columns, rows);
    }

    private static List<ExportRow> rows(int count) {
        List<ExportRow> data = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            data.add(row(Map.of("task_id", String.format("%06d", i), "name", "任务" + i,
                "plan_start", LocalDate.of(2026, 12, 20), "duration", "SUM(A5:A5)")));
        }
        return data;
    }

    private static ExportRow row(Map<String, Object> values) {
        return new ExportRow(values);
    }

    /**
     * 造一份带样式的模板：标题合并单元格、第 4 行表头、第 5 行数据行样式、公式列。
     */
    private static byte[] template() throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("投产分时");
            Row title = sheet.createRow(0);
            title.createCell(0).setCellValue("投产分时计划");
            for (int c = 1; c <= 3; c++) {
                title.createCell(c);
            }
            sheet.addMergedRegion(new CellRangeAddress(0, 0, 0, 3));

            XSSFCellStyle headerStyle = wb.createCellStyle();
            headerStyle.setBorderBottom(BorderStyle.THIN);
            headerStyle.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            Row header = sheet.createRow(3);
            String[] headers = {"编号", "名称", "开始", "工期合计"};
            for (int c = 0; c < headers.length; c++) {
                Cell cell = header.createCell(c);
                cell.setCellValue(headers[c]);
                cell.setCellStyle(headerStyle);
            }

            XSSFCellStyle dataStyle = wb.createCellStyle();
            dataStyle.setBorderBottom(BorderStyle.THIN);
            dataStyle.setBorderTop(BorderStyle.THIN);
            Row data = sheet.createRow(4);
            for (int c = 0; c < headers.length; c++) {
                Cell cell = data.createCell(c);
                cell.setCellValue("示例");
                cell.setCellStyle(dataStyle);
            }
            data.getCell(3).setCellFormula("SUM(A5:A5)");

            wb.write(out);
            return out.toByteArray();
        }
    }

    @Test
    @DisplayName("渲染完不残留临时文件（SXSSF 必须 dispose）")
    void cleansUpTempFiles() throws IOException {
        // 回归 D-10：SXSSFWorkbook 只 close() 不 dispose()，临时 XML 全留在磁盘上。
        // 压测时 100 份 10 万行导出叠了几 G，把盘写满。
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("poi-dispose-");
        try {
            PoiTemplateRenderer r = new PoiTemplateRenderer(
                PoiTemplateRenderer.DEFAULT_WINDOW_SIZE, dir);
            // 窗口 500 行，写 1200 行必定刷盘，能真正产生临时文件
            r.render(request(template(), rows(1200)));

            try (java.util.stream.Stream<java.nio.file.Path> s =
                     java.nio.file.Files.list(dir)) {
                assertThat(s.count())
                    .as("渲染结束后临时目录里不应有残留文件：%s", dir)
                    .isZero();
            }
        } finally {
            try (java.util.stream.Stream<java.nio.file.Path> s =
                     java.nio.file.Files.walk(dir)) {
                s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try {
                        java.nio.file.Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                        // 清理失败不影响断言结果
                    }
                });
            }
        }
    }
}
