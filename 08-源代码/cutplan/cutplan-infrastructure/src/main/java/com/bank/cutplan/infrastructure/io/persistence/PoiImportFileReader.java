package com.bank.cutplan.infrastructure.io.persistence;

import com.bank.cutplan.io.domain.repository.ImportFileReader;
import com.bank.cutplan.io.domain.repository.ObjectStorage;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;

/**
 * 用 POI 读导入文件（T-S4-04）。
 *
 * <p>读出来的是「字符串、日期、数字、布尔」四种 Java 类型，
 * 领域层只做类型转换，不认 POI 的 CellType：
 * POI 是基础设施的实现细节，渗进领域层就再也换不掉 POI 了。
 *
 * <p>行号不能重新编号：Excel 里常有整行空的行，读的时候跳过了，
 * 但错误提示必须说的是业务方在 Excel 里看到的那一行（第 12 行），
 * 否则用户拿着「第 3 行」去 Excel 里找「第 7 行」，越修越乱。
 */
public class PoiImportFileReader implements ImportFileReader {

    private final ObjectStorage storage;

    public PoiImportFileReader(ObjectStorage storage) {
        this.storage = storage;
    }

    @Override
    public SheetData read(String fileToken) {
        byte[] content = storage.get(fileToken);
        try (Workbook workbook = WorkbookFactory.create(new ByteArrayInputStream(content))) {
            if (workbook.getNumberOfSheets() == 0) {
                return new SheetData(List.of());
            }
            Sheet sheet = workbook.getSheetAt(0);
            List<List<Object>> rows = new ArrayList<>();
            for (int i = 0; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null) {
                    rows.add(List.of());
                    continue;
                }
                rows.add(valuesOf(row));
            }
            return new SheetData(rows);
        } catch (IOException | RuntimeException e) {
            // 用户上传一个改了后缀的 csv、或截断的 xlsx，POI 抛的是 IOException /
            // POIXMLException。这不是系统故障，是文件不合格——必须回 400 的业务码
            // （E30613），否则前端只会弹「系统繁忙」让用户重试，越重试越茫然。
            throw new BusinessException(ErrorCode.E30613, e);
        }
    }

    /** 取一行的值：字符串、日期、数字、布尔；空单元格给 null。 */
    private List<Object> valuesOf(Row row) {
        int last = row.getLastCellNum();
        List<Object> values = new ArrayList<>();
        for (int i = 0; i < last; i++) {
            values.add(valueOf(row.getCell(i)));
        }
        return values;
    }

    private Object valueOf(Cell cell) {
        if (cell == null) {
            return null;
        }
        CellType type = cell.getCellType();
        if (type == CellType.FORMULA) {
            type = cell.getCachedFormulaResultType();
        }
        return switch (type) {
            case STRING -> cell.getStringCellValue();
            case NUMERIC -> DateUtil.isCellDateFormatted(cell)
                // 不截成 LocalDate：本系统是分时计划，单元格里的 08:30 必须活到分钟（D-26）
                ? cell.getLocalDateTimeCellValue()
                : cell.getNumericCellValue();
            case BOOLEAN -> cell.getBooleanCellValue();
            case BLANK, _NONE, ERROR -> null;
            default -> null;
        };
    }
}
