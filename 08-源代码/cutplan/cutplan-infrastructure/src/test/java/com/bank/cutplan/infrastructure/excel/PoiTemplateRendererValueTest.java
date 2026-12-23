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
import java.util.Date;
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
 * 导出渲染器的**取值转换与失败路径**（T-S4-02）。
 *
 * <p>主测试盯「导出结果对不对」，这一组盯的是**出错时会怎样**：
 * 导出是异步任务，异常若被吞掉，用户只会拿到一份「缺列 / 空列」的文件，
 * 而且是在领导面前打开时才发现。所以每一条转换失败都必须当场抛，且文案要指到列。
 */
@DisplayName("PoiTemplateRenderer 取值与失败路径")
class PoiTemplateRendererValueTest {

    @TempDir
    Path tmp;

    // ---------- 取值类型 ----------

    @Test
    @DisplayName("数字列：字符串 \" 12.5 \" 能转（模板下载再上传的常见形态）")
    void numberFromText() throws IOException {
        byte[] out = render(
            List.of(new ExportColumn(0, "n", CellType.NUMBER)),
            Map.of("n", " 12.5 "));

        assertThat(cell(out, 0).getNumericCellValue()).isEqualTo(12.5);
    }

    @Test
    @DisplayName("数字列：非数字串当场抛，且文案带列名（否则只看到 NumberFormatException）")
    void numberFromGarbageFails() {
        assertThatThrownBy(() -> render(
            List.of(new ExportColumn(0, "n", CellType.NUMBER)),
            Map.of("n", "两小时")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("n")
            .hasMessageContaining("两小时");
    }

    @Test
    @DisplayName("布尔列：认 true/是，也认 false/否；其余一律抛")
    void booleanParsing() throws IOException {
        assertThat(cell(render(List.of(new ExportColumn(0, "b", CellType.BOOLEAN)),
            Map.of("b", "是")), 0).getBooleanCellValue()).isTrue();
        assertThat(cell(render(List.of(new ExportColumn(0, "b", CellType.BOOLEAN)),
            Map.of("b", "FALSE")), 0).getBooleanCellValue()).isFalse();

        assertThatThrownBy(() -> render(List.of(new ExportColumn(0, "b", CellType.BOOLEAN)),
            Map.of("b", "也许")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("布尔");
    }

    @Test
    @DisplayName("工期列按文本写：2.5d 不能被 Excel 当数字（否则单位丢了）")
    void durationAsText() throws IOException {
        Cell cell = cell(render(List.of(new ExportColumn(0, "d", CellType.DURATION)),
            Map.of("d", "2.5d")), 0);

        // 写成字符串单元格即可：Excel 不会把「2.5d」当数字
        assertThat(cell.getStringCellValue()).isEqualTo("2.5d");
        assertThat(cell.getCellType()).isSameAs(org.apache.poi.ss.usermodel.CellType.STRING);
    }

    @Test
    @DisplayName("公式列：开头的 = 去掉（不去掉 Excel 会当成文本，整列显示 #NAME?）")
    void formulaStripsLeadingEquals() throws IOException {
        assertThat(cell(render(List.of(new ExportColumn(0, "f", CellType.FORMULA)),
            Map.of("f", "=SUM(B5:C5)")), 0).getCellFormula()).isEqualTo("SUM(B5:C5)");
        // 没有 = 的也照写，不能因为「看起来不像公式」就跳过
        assertThat(cell(render(List.of(new ExportColumn(0, "f", CellType.FORMULA)),
            Map.of("f", "SUM(B5:C5)")), 0).getCellFormula()).isEqualTo("SUM(B5:C5)");
    }

    @Test
    @DisplayName("日期列：LocalDate / LocalDateTime / java.util.Date 都收，别的类型抛")
    void dateSources() throws IOException {
        assertThat(cell(render(List.of(new ExportColumn(0, "d", CellType.DATE)),
            Map.of("d", LocalDate.of(2026, 12, 20))), 0).getDateCellValue()).isNotNull();
        assertThat(cell(render(List.of(new ExportColumn(0, "d", CellType.DATE)),
            Map.of("d", LocalDateTime.of(2026, 12, 20, 8, 30))), 0).getDateCellValue())
            .isNotNull();
        assertThat(cell(render(List.of(new ExportColumn(0, "d", CellType.DATE)),
            Map.of("d", new Date())), 0).getDateCellValue()).isNotNull();

        assertThatThrownBy(() -> render(List.of(new ExportColumn(0, "d", CellType.DATE)),
            Map.of("d", "2026-12-20")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("日期");
    }

    @Test
    @DisplayName("日期时间列：LocalDate 也收（补成零点），不能因为「没有时分」就抛")
    void dateTimeAcceptsDate() throws IOException {
        Cell cell = cell(render(List.of(new ExportColumn(0, "t", CellType.DATETIME)),
            Map.of("t", LocalDate.of(2026, 12, 20))), 0);

        assertThat(cell.getLocalDateTimeCellValue().toLocalDate())
            .isEqualTo(LocalDate.of(2026, 12, 20));
    }

    @Test
    @DisplayName("日期时间列：认不出的值抛，文案指到列")
    void dateTimeRejectsGarbage() {
        assertThatThrownBy(() -> render(List.of(new ExportColumn(0, "t", CellType.DATETIME)),
            Map.of("t", 20261220)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("日期时间");
    }

    // ---------- 模板复制 ----------

    @Test
    @DisplayName("表头里的公式/布尔/错误值都要照搬（公式按公式搬，不能算成常量）")
    void copiesHeaderCellKinds() throws IOException {
        byte[] template = templateWithKinds();
        byte[] out = renderer(new PoiTemplateRenderer()).render(new RenderRequest(template,
            "A4", 3, List.of(new ExportColumn(0, "v", CellType.TEXT)),
            List.of(new ExportRow(Map.of("v", "x")))));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(0).getCell(0).getCellFormula()).isEqualTo("1+1");
            assertThat(sheet.getRow(0).getCell(1).getBooleanCellValue()).isTrue();
            assertThat(sheet.getRow(0).getCell(2).getErrorCellValue())
                .isEqualTo((byte) 0x07);
            // 空白单元格搬过去还是空白，不会被写成 0
            assertThat(sheet.getRow(0).getCell(3).getCellType())
                .as("空白单元格搬过去还是空白")
                .isSameAs(org.apache.poi.ss.usermodel.CellType.BLANK);
        }
    }

    @Test
    @DisplayName("合并单元格只有左上角有值：其余角不能重复写（否则文件打不开）")
    void mergedNonAnchorSkipped() throws IOException {
        byte[] template;
        try (XSSFWorkbook wb = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("S");
            Row row = sheet.createRow(0);
            row.createCell(0).setCellValue("标题");
            row.createCell(1).setCellValue("不该出现");
            sheet.addMergedRegion(new CellRangeAddress(0, 0, 0, 1));
            sheet.createRow(3).createCell(0).setCellValue("数据区");
            wb.write(out);
            template = out.toByteArray();
        }

        byte[] out = renderer(new PoiTemplateRenderer()).render(new RenderRequest(template,
            "A4", 3, List.of(new ExportColumn(0, "v", CellType.TEXT)),
            List.of(new ExportRow(Map.of("v", "x")))));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            assertThat(wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue())
                .isEqualTo("标题");
        }
    }

    @Test
    @DisplayName("模板只有表头、没有锚点行样式：不抛，按无样式写（新建模板的真实情况）")
    void styleRowMissing() throws IOException {
        byte[] template;
        try (XSSFWorkbook wb = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("S");
            sheet.createRow(0).createCell(0).setCellValue("表头");
            wb.write(out);
            template = out.toByteArray();
        }

        byte[] out = renderer(new PoiTemplateRenderer()).render(new RenderRequest(template,
            "A2", 2, List.of(new ExportColumn(0, "v", CellType.TEXT)),
            List.of(new ExportRow(Map.of("v", "x")))));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            assertThat(wb.getSheetAt(0).getRow(1).getCell(0).getStringCellValue())
                .isEqualTo("x");
        }
    }

    // ---------- 目录与模板失败 ----------

    @Test
    @DisplayName("临时目录被人工删掉：渲染前补建，不报错")
    void recreatesDeletedTempDir() throws IOException {
        Path dir = tmp.resolve("poi-gone");
        PoiTemplateRenderer r = new PoiTemplateRenderer(100, dir);
        Files.delete(dir);

        byte[] out = r.render(new RenderRequest(templateWithKinds(), "A4", 3,
            List.of(new ExportColumn(0, "v", CellType.TEXT)),
            List.of(new ExportRow(Map.of("v", "x")))));

        assertThat(out).isNotEmpty();
        assertThat(Files.exists(dir)).isTrue();
    }

    @Test
    @DisplayName("临时目录位置被一个普通文件占着：明确抛 UncheckedIOException，不写半截文件")
    void tempDirIsFileFails() throws IOException {
        Path file = tmp.resolve("not-a-dir");
        Files.writeString(file, "x");

        assertThatThrownBy(() -> new PoiTemplateRenderer(100, file))
            .isInstanceOf(UncheckedIOException.class);
    }

    @Test
    @DisplayName("模板不是 xlsx（用户把 xls 改了扩展名）：翻中文提示，不能漏 POI 英文异常（L-74）")
    void badTemplateFails() {
        assertThatThrownBy(() -> renderer(new PoiTemplateRenderer()).render(
            new RenderRequest("not a workbook".getBytes(), "A2", 1,
                List.of(new ExportColumn(0, "v", CellType.TEXT)), List.of())))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining(".xlsx")
            .hasMessageContaining("扩展名");
    }

    @Test
    @DisplayName("空数据行：只出表头，不抛（首日无计划的正常情况）")
    void emptyRows() throws IOException {
        byte[] out = renderer(new PoiTemplateRenderer()).render(new RenderRequest(
            templateWithKinds(), "A4", 3, List.of(new ExportColumn(0, "v", CellType.TEXT)),
            List.of()));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            // Row 实现 Iterable<Cell>，转 Object 才能走 isNull 重载
            assertThat((Object) wb.getSheetAt(0).getRow(3)).isNull();
        }
    }

    @Test
    @DisplayName("tmpDir() 返回绝对规范路径：运维照着这条路径去清理")
    void tmpDirIsAbsolute() {
        PoiTemplateRenderer r = new PoiTemplateRenderer(100, tmp.resolve("a/../b"));

        assertThat(r.tmpDir().isAbsolute()).isTrue();
        assertThat(r.tmpDir().toString()).doesNotContain("..");
    }

    // ---------- 脚手架 ----------

    private static PoiTemplateRenderer renderer(PoiTemplateRenderer r) {
        return r;
    }

    /** 显式类型转换，避免 assertThat(Object) 与 assertThat(Iterable) 重载歧义。 */
    private static byte[] bytes(Object value) {
        return (byte[]) value;
    }

    private byte[] render(List<ExportColumn> columns, Map<String, Object> values)
            throws IOException {
        return renderer(new PoiTemplateRenderer()).render(new RenderRequest(templateWithKinds(),
            "A4", 3, columns, List.of(new ExportRow(new LinkedHashMap<>(values)))));
    }

    private static Cell cell(byte[] xlsx, int column) throws IOException {
        XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx));
        return wb.getSheetAt(0).getRow(3).getCell(column);
    }

    /** 三行表头：第 1 行故意放公式/布尔/错误/空白四种单元格。 */
    private static byte[] templateWithKinds() throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("S");
            Row row0 = sheet.createRow(0);
            row0.createCell(0).setCellFormula("1+1");
            row0.createCell(1).setCellValue(true);
            row0.createCell(2).setCellErrorValue((byte) 0x07);
            row0.createCell(3);
            for (int r = 1; r <= 2; r++) {
                sheet.createRow(r).createCell(0).setCellValue("第" + r + "行");
            }
            sheet.createRow(3).createCell(0).setCellValue("数据区");
            wb.write(out);
            return out.toByteArray();
        }
    }

    /** 供将来扩展的占位：当前未被任何用例引用，保留可读的构造入口。 */
    private static List<ExportRow> rows() {
        return new ArrayList<>();
    }
}