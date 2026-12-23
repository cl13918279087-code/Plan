package com.bank.cutplan.infrastructure.excel;

import com.bank.cutplan.io.domain.model.CellType;
import com.bank.cutplan.io.domain.model.ExportColumn;
import com.bank.cutplan.io.domain.model.ExportRow;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/**
 * 导出渲染器（T-S4-02，设计 §5.9.2）。
 *
 * <p>用用户给的那份 Excel 骨架当模板，往指定位置填数据。三个必须处理的细节：
 * <ol>
 *   <li><b>样式克隆</b>：模板行样式要逐单元格克隆到新行，否则导出的文件样式全丢；</li>
 *   <li><b>公式重算</b>：{@code setForceFormulaRecalculation(true)}，
 *       否则 Excel 打开时公式列显示 0 或旧值；</li>
 *   <li><b>编号按文本写</b>：{@code setCellValue(String)} + 文本格式，
 *       否则 {@code 000123} 变 {@code 123}（需求 V1.2 点名的风险点）。</li>
 * </ol>
 *
 * <p><b>为什么是「读模板 → 复制结构 → 新建 SXSSF 写数据」三步</b>：
 * SXSSF 是流式只写模式，而且 {@code SXSSFWorkbook(XSSFWorkbook)} 这个「拿模板转流式」
 * 的构造器会把模板里已有的行统统标记成「已经写到磁盘」——
 * 往模板行上写值会直接抛
 * {@code Attempting to write a row[4] in the range [0,4] that is already written to disk}。
 * 而锚点行恰恰常常是模板里的示例数据行。所以这里改成：先把模板的表头、合并区、列宽
 * 与样式读出来，再在一个干净的 SXSSF 工作簿里重建，数据行才有地方写。
 *
 * <p>样式只克隆一次并缓存：每行每列都 {@code cloneStyleFrom} 的话，
 * 样式表会按「行数 × 列数」膨胀，导出到一半就 OOM。
 */
// final：构造器里校验窗口大小会抛异常（CT_CONSTRUCTOR_THROW），可继承时半初始化实例
// 有被 finalize 攻击看到的可能；本类无继承需求。
public final class PoiTemplateRenderer {

    /** SXSSF 滑动窗口大小（设计 §5.9.2：窗口 500 行，避免 OOM）。 */
    public static final int DEFAULT_WINDOW_SIZE = 500;

    /** 文本格式：Excel 内置格式号 49 就是「@」。 */
    private static final short TEXT_FORMAT = 49;

    /** 日期格式。 */
    private static final String DATE_FORMAT = "yyyy-mm-dd";

    /** 日期时间格式：分时计划必须导到分钟，否则导回来的时间全落在零点（D-27）。 */
    private static final String DATETIME_FORMAT = "yyyy-mm-dd hh:mm";

    /** 样式克隆缓存的类别标记。 */
    private static final int STYLE_PLAIN = 0;
    private static final int STYLE_TEXT = 1;
    private static final int STYLE_DATE = 2;
    private static final int STYLE_DATETIME = 3;

    /** 模板里要复制的列数上限（够用即可，模板列更多时按实际数据列自适应）。 */
    private static final int TEMPLATE_COLUMN_LIMIT = 64;

    private final int windowSize;

    /** POI 临时文件目录。SXSSF 每写满一个窗口就把行刷到磁盘上的临时 XML。 */
    private final java.nio.file.Path tmpDir;

    public PoiTemplateRenderer() {
        this(DEFAULT_WINDOW_SIZE);
    }

    public PoiTemplateRenderer(int windowSize) {
        // 默认给测试用：落在系统临时目录下的应用专属子目录（不带 poifiles 默认目录），
        // 生产路径由 ExportWiring 按配置注入。
        this(windowSize, java.nio.file.Paths.get(
            System.getProperty("java.io.tmpdir"), "cutplan-poi"));
    }

    /**
     * @param windowSize SXSSF 滑动窗口行数
     * @param tmpDir     POI 临时文件目录（必须由应用自己管，不能用系统临时目录）
     */
    public PoiTemplateRenderer(int windowSize, java.nio.file.Path tmpDir) {
        this.windowSize = windowSize;
        this.tmpDir = tmpDir.toAbsolutePath().normalize();
        try {
            java.nio.file.Files.createDirectories(this.tmpDir);
        } catch (IOException e) {
            throw new UncheckedIOException("创建导出临时目录失败：" + this.tmpDir, e);
        }
        // 不能让 POI 用默认的 java.io.tmpdir/poifiles：
        // T-S5-03 压测里 100 个 10 万行导出连续跑，系统把 /var/folders/.../T/poifiles
        // 回收掉了，42 个任务抛 NoSuchFileException 直接失败。
        // 临时文件落在应用目录下，生命周期跟着进程走，系统清理不认识它。
        org.apache.poi.util.TempFile.setTempFileCreationStrategy(
            new org.apache.poi.util.DefaultTempFileCreationStrategy(this.tmpDir.toFile()));
    }

    /** 导出临时目录，便于运维查看与清理。 */
    public java.nio.file.Path tmpDir() {
        return tmpDir;
    }

    /**
     * 渲染导出文件。
     *
     * @param request 渲染请求
     * @return .xlsx 字节
     */
    public byte[] render(RenderRequest request) {
        // 目录可能被人工清理掉，每次渲染前补建（幂等，失败即报错而不是写出半截文件）
        try {
            java.nio.file.Files.createDirectories(tmpDir);
        } catch (IOException e) {
            throw new UncheckedIOException("导出临时目录不可用：" + tmpDir, e);
        }
        try (XSSFWorkbook template = openTemplate(request)) {
            // POI 5.2.x 只有单参构造器（带压缩临时文件的多参版本是 5.3 才有的）
            SXSSFWorkbook workbook = new SXSSFWorkbook(windowSize);
            try {
                XSSFSheet templateSheet = template.getSheetAt(0);
                Sheet sheet = workbook.createSheet(templateSheet.getSheetName());
                CellReference anchor = new CellReference(request.anchorCell());
                int anchorRow = anchor.getRow();
                int anchorCol = anchor.getCol();

                copyTemplateStructure(templateSheet, sheet, request);
                Map<Integer, CellStyle> styles =
                    buildStyles(templateSheet, workbook, request, anchorRow, anchorCol);
                writeRows(sheet, request, anchorRow, anchorCol, styles);
                workbook.setForceFormulaRecalculation(true);
                sheet.createFreezePane(0, Math.max(0, request.headerRow() - 1));
                autoSizeColumns(sheet, request, anchorCol);
                return toBytes(workbook);
            } finally {
                // dispose() 才是删临时文件的那一步：close() 只把流关掉。
                // 不调的话每份 10 万行导出的临时 XML（约 40MB）会全部留着，
                // 100 份就是几个 G —— T-S5-03 压测里就是这样把盘写满的。
                workbook.dispose();
                workbook.close();
            }
        } catch (IOException e) {
            throw new UncheckedIOException("导出文件生成失败", e);
        }
    }

    /**
     * 打开模板工作簿。
     *
     * <p>模板不是真的 .xlsx（最常见：用户把 .xls 直接改了扩展名）时，POI 抛的是
     * {@code NotOfficeXmlFileException}——它是 RuntimeException，不会被下面的
     * {@code catch (IOException)} 接住，最终会以「No valid entries or contents found」
     * 这种英文堆栈冒到导出任务里。这里翻成中文并点明原因，用户才知道该怎么做。
     */
    private static XSSFWorkbook openTemplate(RenderRequest request) throws IOException {
        try {
            return new XSSFWorkbook(new ByteArrayInputStream(request.templateBytes()));
        } catch (org.apache.poi.openxml4j.exceptions.NotOfficeXmlFileException e) {
            throw new IllegalArgumentException(
                "模板不是有效的 .xlsx 文件（常见原因：把 .xls 改了扩展名，请另存为 .xlsx 后重试）", e);
        }
    }

    /**
     * 把模板的结构搬进新工作簿：表头行、合并区域、列宽。
     *
     * <p>只搬表头行（{@code headerRow} 之前的部分）：再往下的行是数据区，
     * 由渲染器自己写，搬过来反而会挡住数据。
     */
    private void copyTemplateStructure(XSSFSheet templateSheet, Sheet target,
                                      RenderRequest request) {
        int headerRows = Math.max(0, request.headerRow() - 1);
        for (int r = 0; r <= headerRows; r++) {
            XSSFRow source = templateSheet.getRow(r);
            if (source == null) {
                continue;
            }
            Row targetRow = target.createRow(r);
            targetRow.setHeight(source.getHeight());
            for (Cell sourceCell : source) {
                if (isMergedNonAnchor(templateSheet, r, sourceCell.getColumnIndex())) {
                    continue;
                }
                Cell targetCell = targetRow.createCell(sourceCell.getColumnIndex());
                copyValue(sourceCell, targetCell);
                copyStyle(targetCell, sourceCell.getCellStyle(), target);
            }
        }
        for (CellRangeAddress region : templateSheet.getMergedRegions()) {
            target.addMergedRegion(region);
        }
        for (int c = 0; c < TEMPLATE_COLUMN_LIMIT; c++) {
            target.setColumnWidth(c, templateSheet.getColumnWidth(c));
        }
    }

    /** 复制单元格的值（公式按公式搬，跨工作簿公式才不会被算成常量）。 */
    private static void copyValue(Cell source, Cell target) {
        switch (source.getCellType()) {
            case STRING -> target.setCellValue(source.getStringCellValue());
            case NUMERIC -> target.setCellValue(source.getNumericCellValue());
            case BOOLEAN -> target.setCellValue(source.getBooleanCellValue());
            case FORMULA -> target.setCellFormula(source.getCellFormula());
            case ERROR -> target.setCellErrorValue(source.getErrorCellValue());
            default -> {
                // BLANK 与 _NONE 无内容可搬
            }
        }
    }

    /** 跨工作簿克隆样式：{@code cloneStyleFrom} 会把字体与数据格式一并复制。 */
    private static void copyStyle(Cell target, CellStyle source, Sheet sheet) {
        if (source == null) {
            return;
        }
        CellStyle cloned = sheet.getWorkbook().createCellStyle();
        cloned.cloneStyleFrom(source);
        target.setCellStyle(cloned);
    }

    /**
     * 预取数据行的样式，按列序号缓存。
     *
     * <p>样式源取锚点行；模板没到锚点行时退而取最后一行
     * （模板常常只有表头，数据行的样式由用户在表头行上给的）。
     */
    private Map<Integer, CellStyle> buildStyles(XSSFSheet templateSheet, Workbook workbook,
                                                RenderRequest request, int anchorRow, int anchorCol) {
        Map<Integer, CellStyle> byColumn = new HashMap<>();
        // 克隆结果按「原样式 + 类别」缓存：同一模板行里多列用同一样式时只克隆一次，
        // 否则样式表会按「行数 × 列数」膨胀，导出到一半就 OOM
        Map<Integer, CellStyle> clones = new HashMap<>();
        int styleRowIndex = Math.min(anchorRow, templateSheet.getLastRowNum());
        XSSFRow styleRow = styleRowIndex < 0 ? null : templateSheet.getRow(styleRowIndex);
        for (ExportColumn column : request.columns()) {
            CellStyle base = baseStyle(styleRow, anchorCol + column.index());
            if (base == null) {
                continue;
            }
            int cloneKey = base.getIndex() * 4 + styleKind(column.type());
            byColumn.put(column.index(), clones.computeIfAbsent(cloneKey,
                k -> styleFor(workbook, base, column.type())));
        }
        return byColumn;
    }

    private static CellStyle baseStyle(XSSFRow templateRow, int column) {
        if (templateRow == null) {
            return null;
        }
        Cell cell = templateRow.getCell(column);
        return cell == null ? null : cell.getCellStyle();
    }

    private static int styleKind(CellType type) {
        if (type == CellType.TEXT) {
            return STYLE_TEXT;
        }
        if (type == CellType.DATE) {
            return STYLE_DATE;
        }
        if (type == CellType.DATETIME) {
            return STYLE_DATETIME;
        }
        return STYLE_PLAIN;
    }

    /** 按类型派生样式：文本列加「@」，日期列加日期格式，其余沿用模板样式。 */
    private static CellStyle styleFor(Workbook workbook, CellStyle base, CellType type) {
        if (type == CellType.TEXT) {
            CellStyle text = workbook.createCellStyle();
            text.cloneStyleFrom(base);
            text.setDataFormat(TEXT_FORMAT);
            return text;
        }
        if (type == CellType.DATE) {
            CellStyle date = workbook.createCellStyle();
            date.cloneStyleFrom(base);
            date.setDataFormat(workbook.createDataFormat().getFormat(DATE_FORMAT));
            return date;
        }
        if (type == CellType.DATETIME) {
            CellStyle dateTime = workbook.createCellStyle();
            dateTime.cloneStyleFrom(base);
            dateTime.setDataFormat(workbook.createDataFormat().getFormat(DATETIME_FORMAT));
            return dateTime;
        }
        CellStyle plain = workbook.createCellStyle();
        plain.cloneStyleFrom(base);
        return plain;
    }

    /** 逐行写数据。 */
    private void writeRows(Sheet sheet, RenderRequest request, int anchorRow, int anchorCol,
                           Map<Integer, CellStyle> styles) {
        List<ExportRow> rows = request.rows();
        for (int i = 0; i < rows.size(); i++) {
            int rowIndex = anchorRow + i;
            Row row = sheet.getRow(rowIndex);
            if (row == null) {
                row = sheet.createRow(rowIndex);
            }
            ExportRow data = rows.get(i);
            for (ExportColumn column : request.columns()) {
                int columnIndex = anchorCol + column.index();
                Cell cell = row.getCell(columnIndex);
                if (cell == null) {
                    cell = row.createCell(columnIndex);
                }
                if (isMergedNonAnchor(sheet, rowIndex, columnIndex)) {
                    // 合并区域里只有左上角那格能写，其余写进去 POI 会直接抛异常
                    continue;
                }
                applyStyle(cell, styles, column);
                writeValue(cell, column, data.valueOf(column.field()));
            }
        }
    }

    private void applyStyle(Cell cell, Map<Integer, CellStyle> styles, ExportColumn column) {
        CellStyle style = styles.get(column.index());
        if (style != null) {
            cell.setCellStyle(style);
        }
    }

    /**
     * 判断某个格子是否落在合并区域里、且不是合并区的左上角。
     *
     * <p>合并区里只有左上角那格能写值，其余格子写了 POI 会抛异常。
     */
    private static boolean isMergedNonAnchor(Sheet sheet, int rowIndex, int columnIndex) {
        for (CellRangeAddress region : sheet.getMergedRegions()) {
            if (region.isInRange(rowIndex, columnIndex)) {
                return region.getFirstRow() != rowIndex || region.getFirstColumn() != columnIndex;
            }
        }
        return false;
    }

    /** 按类型写值。 */
    private void writeValue(Cell cell, ExportColumn column, Object value) {
        if (value == null) {
            // 空字段留空单元格，不写 0：0 会被业务方当成真实值
            return;
        }
        switch (column.type()) {
            case TEXT -> cell.setCellValue(String.valueOf(value));
            case NUMBER -> cell.setCellValue(toNumber(column, value));
            case DATE -> cell.setCellValue(toDate(value));
            case DATETIME -> cell.setCellValue(toDateTime(value));
            case DURATION -> cell.setCellValue(String.valueOf(value));
            case BOOLEAN -> cell.setCellValue(toBoolean(value));
            case FORMULA -> cell.setCellFormula(toFormula(value));
            // 枚举以后新增了类型而这里没跟上时，必须当场报错：
            // 静默跳过会导出空列，业务方拿到文件才发现少了一列
            default -> throw new IllegalStateException("未处理的列类型：" + column.type());
        }
    }

    private static double toNumber(ExportColumn column, Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                "列 " + column.field() + " 的值不是数字：" + value, e);
        }
    }

    private static Date toDate(Object value) {
        if (value instanceof LocalDate date) {
            return Date.from(date.atStartOfDay(ZoneId.systemDefault()).toInstant());
        }
        if (value instanceof LocalDateTime dateTime) {
            return Date.from(dateTime.atZone(ZoneId.systemDefault()).toInstant());
        }
        if (value instanceof Date date) {
            return date;
        }
        throw new IllegalArgumentException("无法识别的日期值：" + value);
    }

    private static Date toDateTime(Object value) {
        if (value instanceof LocalDateTime dateTime) {
            return Date.from(dateTime.atZone(ZoneId.systemDefault()).toInstant());
        }
        if (value instanceof LocalDate date) {
            return Date.from(date.atStartOfDay(ZoneId.systemDefault()).toInstant());
        }
        if (value instanceof Date date) {
            return date;
        }
        throw new IllegalArgumentException("无法识别的日期时间值：" + value);
    }

    private static boolean toBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        String text = String.valueOf(value).trim();
        if ("是".equals(text) || "true".equalsIgnoreCase(text)) {
            return true;
        }
        if ("否".equals(text) || "false".equalsIgnoreCase(text)) {
            return false;
        }
        throw new IllegalArgumentException("无法识别的布尔值：" + value);
    }

    private static String toFormula(Object value) {
        String text = String.valueOf(value).trim();
        return text.startsWith("=") ? text.substring(1) : text;
    }

    /**
     * 列宽自适应：按该列最长内容估算，中文字符按 2 宽算。
     *
     * <p>不直接用 {@code autoSizeColumn}：它依赖字体的度量信息，
     * 在没有字体的服务器上会退化成默认宽度，看起来「没自适应」。
     */
    private void autoSizeColumns(Sheet sheet, RenderRequest request, int anchorCol) {
        for (ExportColumn column : request.columns()) {
            int columnIndex = anchorCol + column.index();
            int width = displayWidth(column.field());
            for (ExportRow row : request.rows()) {
                Object value = row.valueOf(column.field());
                if (value != null) {
                    width = Math.max(width, displayWidth(String.valueOf(value)));
                }
            }
            // Excel 列宽上限 255 字符
            int chars = Math.min(width + 2, 255);
            sheet.setColumnWidth(columnIndex, chars * 256);
        }
    }

    /** 显示宽度：中文与全角字符算 2，其余算 1。 */
    private static int displayWidth(String text) {
        int width = 0;
        for (int i = 0; i < text.length(); i++) {
            width += text.charAt(i) > 0x2E80 ? 2 : 1;
        }
        return width;
    }

    private static byte[] toBytes(SXSSFWorkbook workbook) throws IOException {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            workbook.write(out);
            return out.toByteArray();
        }
    }
}
