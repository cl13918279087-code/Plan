package com.bank.cutplan.io.domain.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 导入文件里的一行（T-S4-04）。
 *
 * <p>取值用 Map 而不是固定字段：导入文件的列是业务方自己排的，
 * 认得出的列名映射成业务字段，认不出的列丢掉——但列的顺序和内容要原样留着，
 * 预览时业务方要看到「我文件里那列到底被当成什么了」。
 *
 * <p>注意 {@code values} 可能含 null 值（空单元格），所以不能用
 * {@code Map.copyOf}：它不接受 null 值，会在构造阶段直接抛 NPE。
 *
 * @param rowNo        Excel 行号（1 起，与业务方在 Excel 里看到的一致）
 * @param taskId       任务编号（可能为空，编号缺失是行错误）
 * @param values       列名 → 值
 * @param errorMessage 这一行的错误说明；null 表示这一行没问题
 */
public record ImportRow(int rowNo, String taskId, Map<String, String> values,
                        String errorMessage) {

    public ImportRow {
        if (rowNo < 1) {
            throw new IllegalArgumentException("行号必须从 1 开始：" + rowNo);
        }
        values = values == null ? Map.of()
            : Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    /** 这一行有没有错。 */
    public boolean hasError() {
        return errorMessage != null;
    }
}
