package com.bank.cutplan.infrastructure.excel;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/**
 * 系统默认导出模板（T-S4-03）。
 *
 * <p>用户没上传模板时用它兜底：表头 + 一行带边框的样式行，
 * 数据从第 5 行开始填（锚点 A5）。样式行是给「克隆样式」用的源——
 * 渲染器克隆的是这一行的样式，不是表头样式。
 */
public final class DefaultTemplateFactory {

    /** 默认锚点：数据从 A5 开始（表头在第 4 行）。 */
    public static final String ANCHOR_CELL = "A5";

    /** 默认表头行号。 */
    public static final int HEADER_ROW = 4;

    private DefaultTemplateFactory() {
    }

    /**
     * 造一份默认模板。
     *
     * @param headers 表头文字（顺序即列顺序）
     * @return .xlsx 字节
     */
    public static byte[] build(String... headers) {
        try (XSSFWorkbook workbook = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("投产分时");

            CellStyle headerStyle = workbook.createCellStyle();
            headerStyle.setBorderBottom(BorderStyle.THIN);
            headerStyle.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            Row header = sheet.createRow(HEADER_ROW - 1);
            for (int c = 0; c < headers.length; c++) {
                var cell = header.createCell(c);
                cell.setCellValue(headers[c]);
                cell.setCellStyle(headerStyle);
            }

            CellStyle dataStyle = workbook.createCellStyle();
            dataStyle.setBorderBottom(BorderStyle.THIN);
            dataStyle.setBorderTop(BorderStyle.THIN);
            Row data = sheet.createRow(HEADER_ROW);
            for (int c = 0; c < headers.length; c++) {
                var cell = data.createCell(c);
                cell.setCellValue("");
                cell.setCellStyle(dataStyle);
            }

            workbook.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("默认模板生成失败", e);
        }
    }
}
