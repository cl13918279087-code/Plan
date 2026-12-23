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
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 导出渲染器的兜底分支（T-S4-02）。
 *
 * <p>盯住三条会静默出错的路径：临时目录被人工清理成普通文件时必须报错而不是写出半截文件；
 * 模板根本没有数据行样式时仍要能渲染；布尔列原本是 Boolean 对象时不能被当成字符串 "true" 写进去。
 */
class PoiTemplateRendererFallbackTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("临时目录在两次渲染之间被占成普通文件 → 抛中文错误，不产出半截文件")
    void unusableTmpDirFails() throws IOException {
        Path poiTmp = tempDir.resolve("poi-tmp");
        PoiTemplateRenderer renderer = new PoiTemplateRenderer(100, poiTmp);
        // 构造器建好目录后，运维把目录删了、又放了个同名普通文件占位
        Files.delete(poiTmp);
        Files.write(poiTmp, new byte[] {0});

        assertThatThrownBy(() -> renderer.render(request(template(), columns(), rows())))
            .isInstanceOf(UncheckedIOException.class)
            .hasMessageContaining("导出临时目录不可用");
    }

    @Test
    @DisplayName("模板只有表头、锚点行不存在：样式缺省但仍写出数据行")
    void rendersWithoutAnchorRowStyle() throws IOException {
        PoiTemplateRenderer renderer = new PoiTemplateRenderer(100, tempDir.resolve("tmp"));

        byte[] out = renderer.render(request(templateWithoutDataRow(), columns(), rows()));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(4).getCell(0).getStringCellValue()).isEqualTo("000001");
            assertThat(sheet.getRow(3).getCell(0).getStringCellValue()).isEqualTo("编号");
        }
    }

    @Test
    @DisplayName("布尔列：Boolean 对象与中文字面量都写对，脏值当场报错")
    void booleanColumnValues() throws IOException {
        PoiTemplateRenderer renderer = new PoiTemplateRenderer(100, tempDir.resolve("tmp"));
        List<ExportColumn> columns = List.of(new ExportColumn(0, "flag", CellType.BOOLEAN));
        List<ExportRow> rows = List.of(
            new ExportRow(Map.of("flag", Boolean.TRUE)),
            new ExportRow(Map.of("flag", "否")));

        byte[] out = renderer.render(request(template(), columns, rows));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(4).getCell(0).getBooleanCellValue()).isTrue();
            assertThat(sheet.getRow(5).getCell(0).getBooleanCellValue()).isFalse();
        }

        List<ExportRow> dirty = List.of(new ExportRow(Map.of("flag", "大概")));
        assertThatThrownBy(() -> renderer.render(request(template(), columns, dirty)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("无法识别的布尔值");
    }

    private static RenderRequest request(byte[] template, List<ExportColumn> columns,
                                         List<ExportRow> rows) {
        return new RenderRequest(template, "A5", 4, columns, rows);
    }

    private static List<ExportColumn> columns() {
        return List.of(new ExportColumn(0, "task_id", CellType.TEXT));
    }

    private static List<ExportRow> rows() {
        return List.of(new ExportRow(Map.of("task_id", "000001")));
    }

    /** 只画标题与表头，第 5 行（锚点行）压根不存在。 */
    private static byte[] templateWithoutDataRow() throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("投产分时");
            sheet.createRow(0).createCell(0).setCellValue("投产分时计划");
            sheet.createRow(3).createCell(0).setCellValue("编号");
            wb.write(out);
            return out.toByteArray();
        }
    }

    /** 标题 + 表头 + 一行带样式的数据行。 */
    private static byte[] template() throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("投产分时");
            sheet.createRow(0).createCell(0).setCellValue("投产分时计划");
            sheet.createRow(3).createCell(0).setCellValue("编号");
            sheet.createRow(4).createCell(0).setCellValue("");
            wb.write(out);
            return out.toByteArray();
        }
    }
}
