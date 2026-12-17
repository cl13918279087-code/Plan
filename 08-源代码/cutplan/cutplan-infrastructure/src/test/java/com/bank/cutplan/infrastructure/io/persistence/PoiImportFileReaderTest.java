package com.bank.cutplan.infrastructure.io.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.io.domain.repository.ImportFileReader;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导入文件读取（T-S4-04）。
 *
 * <p>盯住两件事：日期单元格要读成日期（不是 Excel 序列号），
 * 以及空行不能把后面的行号顶掉——错误提示里的行号必须是 Excel 里看到的行号。
 */
class PoiImportFileReaderTest {

    @Test
    @DisplayName("读出文本、数字、日期与布尔")
    void readsCellTypes() throws Exception {
        byte[] file = workbook(sheet -> {
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("编号");
            header.createCell(1).setCellValue("工期");
            header.createCell(2).setCellValue("计划开始");
            header.createCell(3).setCellValue("里程碑");
            Row data = sheet.createRow(1);
            data.createCell(0).setCellValue("000001");
            data.createCell(1).setCellValue(60);
            // 日期单元格必须带日期格式：Excel 里日期就是「序列号 + 日期格式」，
            // 只有格式在，POI 才认得出这格是日期而不是普通数字
            CellStyle dateStyle = sheet.getWorkbook().createCellStyle();
            dateStyle.setDataFormat(
                sheet.getWorkbook().createDataFormat().getFormat("yyyy-mm-dd"));
            Cell dateCell = data.createCell(2);
            dateCell.setCellValue(LocalDate.of(2026, 12, 14));
            dateCell.setCellStyle(dateStyle);
            data.createCell(3).setCellValue(true);
        });

        ImportFileReader.SheetData data = reader().read(store(file));

        assertThat(data.rows()).hasSize(2);
        List<Object> row = data.rows().get(1);
        assertThat(row.get(0)).isEqualTo("000001");
        assertThat(row.get(1)).isEqualTo(60.0);
        // 日期单元格读成 LocalDateTime（零点）：分时计划不能把时间截成日期（D-26），
        // 只填日期的单元格自然就是当日零点
        assertThat(row.get(2)).isEqualTo(LocalDateTime.of(2026, 12, 14, 0, 0));
        assertThat(row.get(3)).isEqualTo(true);
    }

    @Test
    @DisplayName("空行保留占位，行号不错位")
    void keepsEmptyRowsAsPlaceholders() throws Exception {
        byte[] file = workbook(sheet -> {
            sheet.createRow(0).createCell(0).setCellValue("编号");
            sheet.createRow(1).createCell(0).setCellValue("000001");
            sheet.createRow(3).createCell(0).setCellValue("000003");
        });

        ImportFileReader.SheetData data = reader().read(store(file));

        assertThat(data.rows()).hasSize(4);
        assertThat(data.rows().get(2)).isEmpty();
        assertThat(data.rows().get(3).get(0)).isEqualTo("000003");
    }

    @Test
    @DisplayName("编号按文本读，前导零不丢")
    void keepsTaskIdAsText() throws Exception {
        byte[] file = workbook(sheet -> {
            sheet.createRow(0).createCell(0).setCellValue("编号");
            sheet.createRow(1).createCell(0).setCellValue("000123");
        });

        ImportFileReader.SheetData data = reader().read(store(file));

        assertThat(data.rows().get(1).get(0)).isEqualTo("000123");
    }

    @Test
    @DisplayName("不是 xlsx（改了后缀的 csv / 截断文件）：报 E30613，不是 500 系统繁忙")
    void rejectsNonWorkbookContent() {
        byte[] notExcel = "编号,名称\n000001,割接准备\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);

        assertThatThrownBy(() -> reader().read(store(notExcel)))
            .isInstanceOf(com.bank.cutplan.shared.BusinessException.class)
            .hasFieldOrPropertyWithValue("code", com.bank.cutplan.shared.ErrorCode.E30613);
    }

    private static PoiImportFileReader reader() {
        return new PoiImportFileReader(new MemoryStorage());
    }

    private static String store(byte[] file) {
        MemoryStorage storage = new MemoryStorage();
        storage.put("imports/1/a.xlsx", file);
        return "imports/1/a.xlsx";
    }

    private static byte[] workbook(SheetBuilder builder) throws Exception {
        try (Workbook workbook = new XSSFWorkbook()) {
            Sheet sheet = workbook.createSheet("导入");
            builder.build(sheet);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            workbook.write(out);
            return out.toByteArray();
        }
    }

    /** 建表的回调。 */
    private interface SheetBuilder {
        void build(Sheet sheet);
    }

    /** 内存对象存储：测试里只管存取。 */
    private static final class MemoryStorage
        implements com.bank.cutplan.io.domain.repository.ObjectStorage {

        private static final Map<String, byte[]> CONTENT = new ConcurrentHashMap<>();

        @Override
        public String put(String key, byte[] content) {
            CONTENT.put(key, content);
            return key;
        }

        @Override
        public byte[] get(String key) {
            return CONTENT.get(key);
        }

    }
}
