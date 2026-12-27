package com.bank.cutplan.infrastructure.pdf;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

/**
 * 甘特图 PDF 渲染（需求 4.21.3）：A4 横向、按时间轴分页、每页重复表头与图例、内嵌中文 TrueType 子集。
 *
 * <p>分页是二维的：先按行块（每页 {@value #ROWS_PER_PAGE} 行）再按时间轴页（默认 30 天），
 * 总页数 = 行块数 × 时间轴页数，行块为外层以便同一批任务的时间轴连续。</p>
 *
 * <p>线程安全：无状态（字体每次导出新加载并随文档关闭），可作为单例 bean 复用。</p>
 */
public final class GanttPdfRenderer {

    /** 默认时间轴每页天数。 */
    public static final int DEFAULT_PAGE_DAYS = 30;

    private static final float PAGE_W = 842f;
    private static final float PAGE_H = 595f;
    private static final float MARGIN = 28f;
    private static final float TITLE_Y = 556f;
    private static final float SUBTITLE_Y = 541f;
    private static final float LEGEND_Y = 525f;
    private static final float BAND_Y = 511f;
    private static final float HEAD_TEXT_Y = 499f;
    private static final float FIRST_ROW_TOP = 491f;
    private static final float ROW_H = 14f;
    private static final int ROWS_PER_PAGE = 32;
    private static final float TIMELINE_LEFT = 336f;
    private static final float TIMELINE_RIGHT = 814f;
    private static final float TITLE_SIZE = 16f;
    private static final float SMALL_SIZE = 8f;
    private static final float TINY_SIZE = 7f;
    private static final float MIN_LABEL_GAP = 18f;
    private static final float SWATCH = 7f;
    private static final long MINUTES_PER_DAY = 1440L;

    private static final float[] COL_LEFT = {28f, 62f, 212f, 272f};
    private static final float[] COL_WIDTH = {34f, 150f, 60f, 64f};
    private static final String[] COL_TITLES = {"编号", "任务名称", "开始", "完成"};

    private static final Color CRITICAL = new Color(217, 0, 0);
    private static final Color NORMAL = new Color(46, 107, 230);
    private static final Color MILESTONE = new Color(40, 40, 40);
    private static final Color GRID = new Color(226, 228, 232);
    private static final Color BAND = new Color(238, 240, 244);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("MM-dd HH:mm");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MM-dd");

    private final GanttPdfFontProvider fonts;

    public GanttPdfRenderer() {
        this(new GanttPdfFontProvider());
    }

    public GanttPdfRenderer(GanttPdfFontProvider fonts) {
        this.fonts = fonts;
    }

    /** 按默认 30 天/页导出。 */
    public byte[] render(GanttPdfModel model) {
        return render(model, DEFAULT_PAGE_DAYS);
    }

    /**
     * 导出 PDF。
     *
     * @param model    渲染模型
     * @param pageDays 时间轴每页天数（≥1）
     * @return PDF 字节
     * @throws PdfFontUnavailableException 找不到可用的中文 .ttf
     */
    public byte[] render(GanttPdfModel model, int pageDays) {
        if (pageDays < 1) {
            throw new IllegalArgumentException("时间轴每页天数必须 ≥1，实际 " + pageDays);
        }
        List<PageSlice> slices = plan(model, pageDays);
        File fontFile = fonts.resolve();
        try (PDDocument doc = new PDDocument()) {
            PDType0Font font = PDType0Font.load(doc, fontFile);
            for (int i = 0; i < slices.size(); i++) {
                drawPage(doc, font, model, slices.get(i), i + 1, slices.size());
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("PDF 渲染失败：" + e.getMessage(), e);
        }
    }

    private List<PageSlice> plan(GanttPdfModel model, int pageDays) {
        LocalDateTime start = model.window().start();
        LocalDateTime end = model.window().end();
        long pageMinutes = (long) pageDays * MINUTES_PER_DAY;
        long totalMinutes = Duration.between(start, end).toMinutes();
        int timePages = (int) Math.max(1L, (totalMinutes + pageMinutes - 1) / pageMinutes);
        List<List<GanttPdfModel.GanttPdfRow>> blocks = rowsPerBlock(model.rows());
        List<PageSlice> slices = new ArrayList<>();
        for (List<GanttPdfModel.GanttPdfRow> block : blocks) {
            for (int t = 0; t < timePages; t++) {
                LocalDateTime from = start.plusMinutes(t * pageMinutes);
                LocalDateTime to = from.plusMinutes(pageMinutes);
                slices.add(new PageSlice(from, to.isAfter(end) ? end : to, block));
            }
        }
        return slices;
    }

    private static List<List<GanttPdfModel.GanttPdfRow>> rowsPerBlock(List<GanttPdfModel.GanttPdfRow> rows) {
        if (rows.isEmpty()) {
            return List.of(List.of());
        }
        List<List<GanttPdfModel.GanttPdfRow>> blocks = new ArrayList<>();
        for (int i = 0; i < rows.size(); i += ROWS_PER_PAGE) {
            blocks.add(rows.subList(i, Math.min(rows.size(), i + ROWS_PER_PAGE)));
        }
        return blocks;
    }

    private void drawPage(PDDocument doc, PDType0Font font, GanttPdfModel model,
                          PageSlice slice, int index, int total) throws IOException {
        PDPage page = new PDPage(new PDRectangle(PAGE_W, PAGE_H));
        doc.addPage(page);
        try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
            drawHead(cs, font, model, slice, index, total);
            drawGrid(cs, slice);
            for (int i = 0; i < slice.rows().size(); i++) {
                drawRow(cs, font, slice.rows().get(i), i, slice);
            }
        }
    }

    private void drawHead(PDPageContentStream cs, PDType0Font font, GanttPdfModel model,
                          PageSlice slice, int index, int total) throws IOException {
        write(cs, font, TITLE_SIZE, MARGIN, TITLE_Y, model.title(), Color.BLACK);
        String sub = model.subtitle() + "   第 " + index + " / " + total + " 页   时间轴 "
                + STAMP.format(slice.from()) + " ~ " + STAMP.format(slice.to());
        write(cs, font, SMALL_SIZE, MARGIN, SUBTITLE_Y, sub, Color.DARK_GRAY);
        drawLegend(cs, font, model.legend(), MARGIN, LEGEND_Y);
        fill(cs, BAND, MARGIN, BAND_Y, TIMELINE_RIGHT - MARGIN, 14f);
        for (int i = 0; i < COL_TITLES.length; i++) {
            write(cs, font, SMALL_SIZE, COL_LEFT[i] + 2f, HEAD_TEXT_Y, COL_TITLES[i], Color.BLACK);
        }
        write(cs, font, SMALL_SIZE, TIMELINE_LEFT + 2f, HEAD_TEXT_Y, "时间轴", Color.BLACK);
        drawDayLabels(cs, font, slice);
    }

    private void drawLegend(PDPageContentStream cs, PDType0Font font,
                            List<GanttPdfModel.PdfLegendItem> items, float x, float y) throws IOException {
        List<GanttPdfModel.PdfLegendItem> shown = items.isEmpty() ? defaultLegend() : items;
        write(cs, font, SMALL_SIZE, x, y, "图例：", Color.BLACK);
        float cursor = x + 30f;
        for (GanttPdfModel.PdfLegendItem item : shown) {
            fill(cs, parseColor(item.colorHex()), cursor, y - 1f, SWATCH, SWATCH);
            cursor += SWATCH + 3f;
            float w = textWidth(font, SMALL_SIZE, item.label());
            write(cs, font, SMALL_SIZE, cursor, y, item.label(), Color.BLACK);
            cursor += w + 12f;
        }
    }

    private static List<GanttPdfModel.PdfLegendItem> defaultLegend() {
        return List.of(new GanttPdfModel.PdfLegendItem("关键路径", "D90000"),
                new GanttPdfModel.PdfLegendItem("普通任务", "2E6BE6"),
                new GanttPdfModel.PdfLegendItem("里程碑", "282828"));
    }

    private void drawDayLabels(PDPageContentStream cs, PDType0Font font, PageSlice slice) throws IOException {
        float dayWidth = dayWidth(slice);
        int step = Math.max(1, (int) Math.ceil(MIN_LABEL_GAP / Math.max(dayWidth, 0.01f)));
        LocalDateTime cursor = slice.from();
        for (int n = 0; cursor.isBefore(slice.to()); n++) {
            if (n % step == 0) {
                write(cs, font, TINY_SIZE, xAt(cursor, slice) + 1f, HEAD_TEXT_Y - 8f,
                        DAY.format(cursor), Color.DARK_GRAY);
            }
            cursor = cursor.plusDays(1);
        }
    }

    private void drawGrid(PDPageContentStream cs, PageSlice slice) throws IOException {
        float bottom = FIRST_ROW_TOP - ROWS_PER_PAGE * ROW_H;
        stroke(cs, GRID, 0.4f, TIMELINE_LEFT, bottom, TIMELINE_LEFT, FIRST_ROW_TOP);
        stroke(cs, GRID, 0.4f, TIMELINE_RIGHT, bottom, TIMELINE_RIGHT, FIRST_ROW_TOP);
        LocalDateTime cursor = slice.from().plusDays(1).toLocalDate().atStartOfDay();
        while (cursor.isBefore(slice.to())) {
            float x = xAt(cursor, slice);
            stroke(cs, GRID, 0.4f, x, bottom, x, FIRST_ROW_TOP);
            cursor = cursor.plusDays(1);
        }
    }

    private void drawRow(PDPageContentStream cs, PDType0Font font, GanttPdfModel.GanttPdfRow row,
                         int rowIndex, PageSlice slice) throws IOException {
        float top = FIRST_ROW_TOP - rowIndex * ROW_H;
        float base = top - 10f;
        stroke(cs, GRID, 0.4f, MARGIN, top - ROW_H, TIMELINE_RIGHT, top - ROW_H);
        String[] cells = {row.wbs(), row.name(), STAMP.format(row.start()), STAMP.format(row.finish())};
        for (int i = 0; i < cells.length; i++) {
            String text = fit(font, TINY_SIZE, cells[i], COL_WIDTH[i] - 4f);
            write(cs, font, TINY_SIZE, COL_LEFT[i] + 2f, base, text, Color.BLACK);
        }
        drawBar(cs, row, top, slice);
    }

    private void drawBar(PDPageContentStream cs, GanttPdfModel.GanttPdfRow row,
                         float top, PageSlice slice) throws IOException {
        LocalDateTime start = row.start();
        LocalDateTime finish = row.finish().isAfter(start) ? row.finish() : start;
        if (!finish.isAfter(slice.from()) || !start.isBefore(slice.to())) {
            return;
        }
        Color solid = row.critical() ? CRITICAL : NORMAL;
        if (row.milestone()) {
            diamond(cs, xAt(start, slice), top - 7f, 3.5f, row.critical() ? CRITICAL : MILESTONE);
            return;
        }
        float x1 = xAt(start.isBefore(slice.from()) ? slice.from() : start, slice);
        float x2 = xAt(finish.isAfter(slice.to()) ? slice.to() : finish, slice);
        if (x2 - x1 < 1f) {
            x2 = x1 + 1f;
        }
        fill(cs, lighter(solid), x1, top - 11f, x2 - x1, 8f);
        float done = x1 + (x2 - x1) * row.clampedProgress() / 100f;
        if (done > x1) {
            fill(cs, solid, x1, top - 11f, done - x1, 8f);
        }
        stroke(cs, solid, 0.5f, x1, top - 11f, x2, top - 11f);
        stroke(cs, solid, 0.5f, x1, top - 3f, x2, top - 3f);
    }

    private void diamond(PDPageContentStream cs, float cx, float cy, float half, Color color)
            throws IOException {
        cs.setNonStrokingColor(color);
        cs.moveTo(cx, cy + half);
        cs.lineTo(cx + half, cy);
        cs.lineTo(cx, cy - half);
        cs.lineTo(cx - half, cy);
        cs.closePath();
        cs.fill();
    }

    private float xAt(LocalDateTime time, PageSlice slice) {
        long total = Math.max(1L, Duration.between(slice.from(), slice.to()).toMinutes());
        double ratio = Duration.between(slice.from(), time).toMinutes() / (double) total;
        ratio = Math.max(0d, Math.min(1d, ratio));
        return TIMELINE_LEFT + (float) (ratio * (TIMELINE_RIGHT - TIMELINE_LEFT));
    }

    private static float dayWidth(PageSlice slice) {
        long minutes = Math.max(1L, Duration.between(slice.from(), slice.to()).toMinutes());
        return (TIMELINE_RIGHT - TIMELINE_LEFT) * MINUTES_PER_DAY / minutes;
    }

    private static String fit(PDType0Font font, float size, String raw, float maxWidth) {
        String text = encodable(font, raw);
        if (textWidth(font, size, text) <= maxWidth) {
            return text;
        }
        String tail = "..";
        float tailWidth = textWidth(font, size, tail);
        StringBuilder out = new StringBuilder();
        float used = 0f;
        for (int i = 0; i < text.length(); i++) {
            String ch = String.valueOf(text.charAt(i));
            float w = textWidth(font, size, ch);
            if (used + w + tailWidth > maxWidth) {
                break;
            }
            out.append(ch);
            used += w;
        }
        return out.append(tail).toString();
    }

    private static String encodable(PDType0Font font, String raw) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            String ch = new String(Character.toChars(cp));
            try {
                font.getStringWidth(ch);
                out.append(ch);
            } catch (IOException | RuntimeException e) {
                out.append('?');
            }
        }
        return out.toString();
    }

    private static float textWidth(PDType0Font font, float size, String text) {
        try {
            return font.getStringWidth(text) / 1000f * size;
        } catch (IOException e) {
            return 0f;
        }
    }

    private static void write(PDPageContentStream cs, PDType0Font font, float size, float x, float y,
                              String raw, Color color) throws IOException {
        cs.beginText();
        cs.setFont(font, size);
        cs.setNonStrokingColor(color);
        cs.newLineAtOffset(x, y);
        cs.showText(encodable(font, raw));
        cs.endText();
    }

    private static void fill(PDPageContentStream cs, Color color, float x, float y, float w, float h)
            throws IOException {
        cs.setNonStrokingColor(color);
        cs.addRect(x, y, w, h);
        cs.fill();
    }

    private static void stroke(PDPageContentStream cs, Color color, float width,
                               float x1, float y1, float x2, float y2) throws IOException {
        cs.setStrokingColor(color);
        cs.setLineWidth(width);
        cs.moveTo(x1, y1);
        cs.lineTo(x2, y2);
        cs.stroke();
    }

    /** 浅底色：向白色混 65%（PDFBox 的 setNonStrokingColor 忽略 alpha，不能靠透明度）。 */
    private static Color lighter(Color color) {
        return new Color(mix(color.getRed()), mix(color.getGreen()), mix(color.getBlue()));
    }

    private static int mix(int channel) {
        return 255 - (255 - channel) * 35 / 100;
    }

    private static Color parseColor(String hex) {
        String clean = hex.trim();
        if (clean.startsWith("#")) {
            clean = clean.substring(1);
        }
        if (clean.length() != 6 && clean.length() != 8) {
            throw new IllegalArgumentException("图例颜色必须是 RRGGBB 或 RRGGBBAA：" + hex);
        }
        int rgb = (int) Long.parseLong(clean.substring(0, 6), 16);
        return new Color(rgb);
    }

    private record PageSlice(LocalDateTime from, LocalDateTime to, List<GanttPdfModel.GanttPdfRow> rows) {
    }
}
