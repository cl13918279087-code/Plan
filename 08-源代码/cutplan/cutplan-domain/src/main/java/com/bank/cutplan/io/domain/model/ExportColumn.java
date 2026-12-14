package com.bank.cutplan.io.domain.model;

/**
 * 导出的列定义（T-S4-02）。
 *
 * <p>列的取值类型由 {@link CellType} 决定，不是渲染时临时判断：
 * 「编号必须写成文本」这类规则要能从列定义上看出来，
 * 否则迟早有人按数字写，000123 就变成了 123。
 *
 * @param index 列序号，从 0 开始，相对锚点单元格
 * @param field 业务字段名，取值从 {@link ExportRow} 里按名字取
 * @param type  字段类型
 */
public record ExportColumn(int index, String field, CellType type) {

    public ExportColumn {
        if (index < 0) {
            throw new IllegalArgumentException("列序号不能为负：" + index);
        }
        if (field == null || field.isBlank()) {
            throw new IllegalArgumentException("列字段名不能为空");
        }
        if (type == null) {
            throw new IllegalArgumentException("列类型不能为空");
        }
    }
}
