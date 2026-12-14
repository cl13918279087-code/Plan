package com.bank.cutplan.io.domain.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 导出的数据行（T-S4-02）。
 *
 * <p>按字段名取值而不是按位置：字段与列的对应关系由 {@link ExportColumn} 决定，
 * 业务侧组装数据时不必关心模板里第几列放什么。
 *
 * @param values 字段值；缺失的字段按空处理（留空单元格，不写 0）
 */
public record ExportRow(Map<String, Object> values) {

    public ExportRow {
        // 不能用 Map.copyOf：它不允许 null 值，而业务组装数据时「字段为空」是常态，
        // 用 copyOf 会在构造阶段直接 NPE；这里只包一层防结构性修改
        values = values == null
            ? Map.of()
            : Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    /** 取字段值；没有或为 null 返回 null。 */
    public Object valueOf(String field) {
        return values.get(field);
    }
}
