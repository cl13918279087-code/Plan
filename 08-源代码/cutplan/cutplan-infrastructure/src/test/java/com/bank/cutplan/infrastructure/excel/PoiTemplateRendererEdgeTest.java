package com.bank.cutplan.infrastructure.excel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.io.domain.model.CellType;
import com.bank.cutplan.io.domain.model.ExportColumn;
import com.bank.cutplan.io.domain.model.ExportRow;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 导出渲染器的边角分支（补 {@link PoiTemplateRendererTest} 没走到的路径）。
 *
 * <p>主流程已有用例守着；这里专攻「模板长得不标准」与「值类型意外」两类：
 * 模板空 sheet、锚点超出模板范围、数据区落在合并区、日期/布尔/公式给了另一种形态。
 * 这些分支的共同点是——写错了不会在常规导出上暴露，只会在某个客户的模板上炸。
 */
class PoiTemplateRendererEdgeTest {

    @TempDir
    Path tempDir;

    private PoiTemplateRenderer renderer() throws IOException {
        Path dir = Files.createDirectories(tempDir.resolve("poi-edge"));
        return new PoiTemplateRenderer(PoiTemplateRenderer.DEFAULT_WINDOW_SIZE, dir);
    }

    // ---------- 临时目录 ----------

    @Test
    @DisplayName("构造器把临时目录建出来，tmpDir() 给的是绝对规范化路径")
    void createsAndExposesTmpDir() {
        Path dir = tempDir.resolve("a/../poi-abs");

        PoiTemplateRenderer r = new PoiTemplateRenderer(500, dir);

        assertThat(r.tmpDir()).isAbsolute().isEqualTo(dir.toAbsolutePath().normalize());
        assertThat(Files.isDirectory(r.tmpDir())).isTrue();
    }

    @Test
    @DisplayName("临时目录位置被占成普通文件时，构造器当场报错并点名路径")
    void rejectsPathThatIsAFile() throws IOException {
        Path occupied = Files.writeString(tempDir.resolve("not-a-dir"), "x");

        assertThatThrownBy(() -> new PoiTemplateRenderer(500, occupied))
            .isInstanceOf(UncheckedIOException.class)
            .hasMessageContaining(occupied.toAbsolutePath().normalize().toString());
    }

    @Test
    @DisplayName("临时目录被人工删掉后，下一次渲染自己补建，不失败")
    void recreatesTmpDirBeforeRender() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("poi-recreate"));
        PoiTemplateRenderer r = new PoiTemplateRenderer(500, dir);
        // 模拟运维清理：整个目录连根删掉
        Files.delete(dir);

        byte[] out = r.render(request(templateWithHeader(), "A5", 4, columns(), rows(2)));

        assertThat(out).isNotEmpty();
        assertThat(Files.isDirectory(dir)).isTrue();
    }

    // ---------- 模板非标准形态 ----------

    @Test
    @DisplayName("模板空 sheet（一行都没有）：不崩，数据照写，样式为空")
    void rendersIntoEmptyTemplateSheet() throws IOException {
        byte[] empty;
        try (XSSFWorkbook wb = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.createSheet("空模板");
            wb.write(out);
            empty = out.toByteArray();
        }

        byte[] result = renderer().render(request(empty, "A1", 1, columns(), rows(2)));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(result))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("000001");
            assertThat(sheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo("000002");
        }
    }

    @Test
    @DisplayName("锚点列超出模板列范围：没有可克隆的样式，值照样写对")
    void writesWhenAnchorIsBeyondTemplateColumns() throws IOException {
        // 模板只有 A～D 列，锚点放到 F 列：baseStyle 取不到单元格，样式表为空
        byte[] result = renderer().render(
            request(templateWithHeader(), "F5", 4, columns(), rows(2)));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(result))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(4).getCell(5).getStringCellValue()).isEqualTo("000001");
            assertThat(sheet.getRow(5).getCell(5).getStringCellValue()).isEqualTo("000002");
        }
    }

    @Test
    @DisplayName("模板表头的数字单元格按数字搬，不当成文本")
    void copiesNumericHeaderValue() throws IOException {
        byte[] template;
        try (XSSFWorkbook wb = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("数字表头");
            Row header = sheet.createRow(3);
            header.createCell(0).setCellValue("编号");
            header.createCell(1).setCellValue(2026.5);
            wb.write(out);
            template = out.toByteArray();
        }

        byte[] result = renderer().render(request(template, "A5", 4, columns(), rows(1)));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(result))) {
            Cell cell = wb.getSheetAt(0).getRow(3).getCell(1);
            assertThat(cell.getCellType().name()).isEqualTo("NUMERIC");
            assertThat(cell.getNumericCellValue()).isEqualTo(2026.5);
        }
    }

    @Test
    @DisplayName("数据行落在模板合并区里：只写左上角，其余跳过而不是抛异常")
    void skipsMergedNonAnchorDataCells() throws IOException {
        byte[] template;
        try (XSSFWorkbook wb = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("合并数据区");
            Row header = sheet.createRow(3);
            for (int c = 0; c < 4; c++) {
                header.createCell(c).setCellValue("列" + c);
            }
            sheet.createRow(4).createCell(0).setCellValue("示例");
            // 数据首行横向合并 A5:B5 —— 合并区里只有 A5 能写
            sheet.addMergedRegion(new CellRangeAddress(4, 4, 0, 1));
            wb.write(out);
            template = out.toByteArray();
        }

        byte[] result = renderer().render(request(template, "A5", 4, columns(), rows(1)));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(result))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(4).getCell(0).getStringCellValue()).isEqualTo("000001");
            // B5 是合并区非左上角，值为空且没有报错
            assertThat(sheet.getRow(4).getCell(1).getStringCellValue()).isEmpty();
        }
    }

    // ---------- 值类型形态 ----------

    @Test
    @DisplayName("DATE 列：LocalDate 写成日期格式，格式串是 yyyy-mm-dd")
    void dateColumnUsesDateFormat() throws IOException {
        List<ExportRow> data = new ArrayList<>();
        data.add(row(Map.of("date", LocalDate.of(2026, 12, 20))));

        byte[] result = renderer().render(request(templateWithHeader(), "A5", 4,
            List.of(new ExportColumn(0, "date", CellType.DATE)), data));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(result))) {
            Cell cell = wb.getSheetAt(0).getRow(4).getCell(0);
            assertThat(cell.getCellStyle().getDataFormatString()).contains("yyyy");
            assertThat(cell.getLocalDateTimeCellValue().toLocalDate())
                .isEqualTo(LocalDate.of(2026, 12, 20));
        }
    }

    @Test
    @DisplayName("DATETIME 列：java.util.Date 也能写，不被当字符串")
    void dateTimeAcceptsJavaUtilDate() throws IOException {
        java.util.Date moment = java.util.Date.from(
            LocalDateTime.of(2026, 12, 20, 21, 15).atZone(java.time.ZoneId.systemDefault())
                .toInstant());
        List<ExportRow> data = new ArrayList<>();
        data.add(row(Map.of("at", moment)));

        byte[] result = renderer().render(request(templateWithHeader(), "A5", 4,
            List.of(new ExportColumn(0, "at", CellType.DATETIME)), data));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(result))) {
            Cell cell = wb.getSheetAt(0).getRow(4).getCell(0);
            assertThat(cell.getCellType().name()).isEqualTo("NUMERIC");
            assertThat(cell.getLocalDateTimeCellValue())
                .isEqualTo(LocalDateTime.of(2026, 12, 20, 21, 15));
        }
    }

    @Test
    @DisplayName("FORMULA 列：不带等号也照写，带了等号去掉（POI 要的是不带 = 的公式体）")
    void formulaAcceptsBothForms() throws IOException {
        List<ExportRow> data = new ArrayList<>();
        data.add(row(Map.of("f", "SUM(A1:A2)")));
        data.add(row(Map.of("f", "=SUM(A1:A2)")));

        byte[] result = renderer().render(request(templateWithHeader(), "A5", 4,
            List.of(new ExportColumn(0, "f", CellType.FORMULA)), data));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(result))) {
            assertThat(wb.getSheetAt(0).getRow(4).getCell(0).getCellFormula())
                .isEqualTo("SUM(A1:A2)");
            assertThat(wb.getSheetAt(0).getRow(5).getCell(0).getCellFormula())
                .isEqualTo("SUM(A1:A2)");
        }
    }

    @Test
    @DisplayName("BOOLEAN 列：认「是/否」也认 true/false，非法值当场报错")
    void booleanAcceptsChineseAndRejectsGarbage() throws IOException {
        List<ExportRow> data = new ArrayList<>();
        data.add(row(Map.of("flag", "是")));
        data.add(row(Map.of("flag", "false")));

        List<ExportColumn> cols = List.of(new ExportColumn(0, "flag", CellType.BOOLEAN));
        byte[] result = renderer().render(request(templateWithHeader(), "A5", 4, cols, data));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(result))) {
            assertThat(wb.getSheetAt(0).getRow(4).getCell(0).getBooleanCellValue()).isTrue();
            assertThat(wb.getSheetAt(0).getRow(5).getCell(0).getBooleanCellValue()).isFalse();
        }

        List<ExportRow> bad = new ArrayList<>();
        bad.add(row(Map.of("flag", "也许")));
        assertThatThrownBy(() -> renderer().render(
            request(templateWithHeader(), "A5", 4, cols, bad)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("也许");
    }

    @Test
    @DisplayName("NUMBER 列拿到非数字：报错里带列名与原值，便于定位是哪一列")
    void numberColumnReportsFieldName() throws IOException {
        List<ExportRow> data = new ArrayList<>();
        data.add(row(Map.of("days", "两天半")));

        assertThatThrownBy(() -> renderer().render(request(templateWithHeader(), "A5", 4,
            List.of(new ExportColumn(0, "days", CellType.NUMBER)), data)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("days")
            .hasMessageContaining("两天半");
    }

    @Test
    @DisplayName("列宽按最长内容估算，超长内容封顶在 Excel 上限（255 字符）")
    void columnWidthIsCapped() throws IOException {
        List<ExportRow> data = new ArrayList<>();
        data.add(row(Map.of("note", "长".repeat(400))));

        byte[] result = renderer().render(request(templateWithHeader(), "A5", 4,
            List.of(new ExportColumn(0, "note", CellType.TEXT)), data));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(result))) {
            assertThat(wb.getSheetAt(0).getColumnWidth(0)).isEqualTo(255 * 256);
        }
    }

    // ---------- 脚手架 ----------

    private static List<ExportColumn> columns() {
        return List.of(
            new ExportColumn(0, "task_id", CellType.TEXT),
            new ExportColumn(1, "name", CellType.TEXT));
    }

    private static RenderRequest request(byte[] template, String anchor, int headerRow,
                                        List<ExportColumn> columns, List<ExportRow> rows) {
        return new RenderRequest(template, anchor, headerRow, columns, rows);
    }

    private static List<ExportRow> rows(int count) {
        List<ExportRow> data = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            data.add(row(Map.of("task_id", String.format("%06d", i), "name", "任务" + i)));
        }
        return data;
    }

    private static ExportRow row(Map<String, Object> values) {
        return new ExportRow(new LinkedHashMap<>(values));
    }

    /** 最小模板：第 4 行表头（0 基 3），A～D 列。 */
    private static byte[] templateWithHeader() throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("模板");
            Row header = sheet.createRow(3);
            for (int c = 0; c < 4; c++) {
                header.createCell(c).setCellValue("列" + c);
            }
            wb.write(out);
            return out.toByteArray();
        }
    }
}
