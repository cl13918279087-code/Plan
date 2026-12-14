package com.bank.cutplan.io.domain.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 导入解析结果（T-S4-04）。
 *
 * <p>解析阶段<b>不中断</b>：一行出错只记一条错误，其余行照常解析。
 * 只有「必填列缺失」这种整体性问题才会直接拒绝整个文件——
 * 那种情况下逐行解析出来的数据没有意义，
 * 逐行报错反而会让业务方以为「只有几行有问题」。
 *
 * @param headerMap     表头匹配结果（列下标 → 字段名）
 * @param rows          解析出来的行（含出错的行）
 * @param errors        行错误（最多 200 条）
 * @param errorsCutOff  错误是否因为超过 200 条被截断
 */
public record ImportParseResult(Map<Integer, String> headerMap, List<ImportRow> rows,
                                 List<ImportRowError> errors, boolean errorsCutOff) {

    /** 错误条数上限：超了就不再收，免得一个坏文件塞爆内存与响应体。 */
    public static final int MAX_ERRORS = 200;

    public ImportParseResult {
        headerMap = headerMap == null ? Map.of() : Collections.unmodifiableMap(
            new LinkedHashMap<>(headerMap));
        rows = rows == null ? List.of() : List.copyOf(rows);
        errors = errors == null ? List.of() : List.copyOf(errors);
    }

    /** 没出错的行。 */
    public List<ImportRow> validRows() {
        return rows.stream().filter(row -> !row.hasError()).toList();
    }

    /** 出错的行数。 */
    public int errorRowCount() {
        return (int) rows.stream().filter(ImportRow::hasError).count();
    }
}
