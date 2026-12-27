package com.bank.cutplan.infrastructure.pdf;

/**
 * 中文字体不可用：宁可整次导出失败并点名找过的路径，也不能静默产出方块字 PDF（需求 4.21.3）。
 */
public class PdfFontUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public PdfFontUnavailableException(String message) {
        super(message);
    }
}
