package com.bank.cutplan.infrastructure.pdf;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 中文字体定位：按「系统属性 → 环境变量 → 平台候选路径」顺序找第一个可读的 .ttf。
 *
 * <p>只接受 .ttf：PDFBox 的 {@code PDType0Font.load(File)} 不支持 .ttc 字体集，遇到 .ttc 直接跳过。</p>
 */
public final class GanttPdfFontProvider {

    /** 指定字体路径的系统属性（测试与部署都用它覆盖）。 */
    public static final String FONT_PROPERTY = "cutplan.pdf.font";
    /** 指定字体路径的环境变量。 */
    public static final String FONT_ENV = "CUTPLAN_PDF_FONT";

    private static final List<String> CANDIDATES = List.of(
            "/Library/Fonts/Arial Unicode.ttf",
            "/System/Library/Fonts/Supplemental/Arial Unicode.ttf",
            "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttf",
            "/usr/share/fonts/truetype/noto/NotoSansSC-Regular.ttf",
            "/usr/local/share/fonts/NotoSansSC-Regular.ttf",
            "C:\\Windows\\Fonts\\simhei.ttf",
            "C:\\Windows\\Fonts\\msyh.ttf");

    private final List<String> candidates;

    public GanttPdfFontProvider() {
        this(CANDIDATES);
    }

    GanttPdfFontProvider(List<String> candidates) {
        this.candidates = List.copyOf(candidates);
    }

    /**
     * 找到可用字体文件。
     *
     * @return 可读的 .ttf
     * @throws PdfFontUnavailableException 逐个路径找过仍不可用，消息里点名所有尝试过的路径
     */
    public File resolve() {
        List<String> tried = new ArrayList<>();
        String prop = System.getProperty(FONT_PROPERTY);
        if (usable(prop)) {
            return new File(prop);
        }
        note(tried, FONT_PROPERTY + "=", prop);
        String env = System.getenv(FONT_ENV);
        if (usable(env)) {
            return new File(env);
        }
        note(tried, FONT_ENV + "=", env);
        for (String candidate : candidates) {
            if (usable(candidate)) {
                return new File(candidate);
            }
            tried.add(candidate);
        }
        throw new PdfFontUnavailableException("未找到可用的中文 TTF 字体，已尝试：" + String.join("；", tried)
                + "。请用 -D" + FONT_PROPERTY + "=<路径> 或环境变量 " + FONT_ENV
                + " 指定字体；只支持 .ttf（.ttc 字体集不支持）");
    }

    private static void note(List<String> tried, String prefix, String value) {
        if (value != null && !value.isBlank()) {
            tried.add(prefix + value);
        }
    }

    private static boolean usable(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        if (!path.toLowerCase(Locale.ROOT).endsWith(".ttf")) {
            return false;
        }
        File file = new File(path);
        return file.isFile() && file.canRead();
    }
}
