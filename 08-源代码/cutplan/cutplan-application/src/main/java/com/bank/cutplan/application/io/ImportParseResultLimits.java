package com.bank.cutplan.application.io;

/**
 * 导入解析的错误条数上限（T-S4-04）。
 *
 * <p>单独成类而不是塞进结果对象：上限是解析阶段的一条规则，
 * 不该让「结果」对象负责回答「多少算多」。
 */
public final class ImportParseResultLimits {

    /** 错误条数上限：超了就不再收，免得一个坏文件塞爆内存与响应体。 */
    public static final int MAX_ERRORS = 200;

    private ImportParseResultLimits() {
    }
}
