package com.bank.cutplan.io.domain.model;

/**
 * 一行的解析错误（T-S4-04）。
 *
 * <p>要精确到「第几行第几列」：业务方拿到「导入有错」这句话是没法处理的，
 * 拿到「第 12 行 D 列：工期不是数字」才能改。
 *
 * @param row     行号（1 起，与 Excel 里看到的一致）
 * @param column  列名（字段名或表头文字）
 * @param message 错误说明
 */
public record ImportRowError(int row, String column, String message) {

    public ImportRowError {
        if (row < 1) {
            throw new IllegalArgumentException("错误行号必须从 1 开始：" + row);
        }
        if (column == null || column.isBlank()) {
            throw new IllegalArgumentException("错误列名不能为空");
        }
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("错误说明不能为空");
        }
    }
}
