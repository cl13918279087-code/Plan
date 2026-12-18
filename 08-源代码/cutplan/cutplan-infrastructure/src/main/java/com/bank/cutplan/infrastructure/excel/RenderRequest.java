package com.bank.cutplan.infrastructure.excel;

import com.bank.cutplan.io.domain.model.ExportColumn;
import com.bank.cutplan.io.domain.model.ExportRow;
import java.util.List;

/**
 * 一次导出的渲染请求（T-S4-02）。
 *
 * @param templateBytes 模板文件字节（.xlsx）
 * @param anchorCell    数据填充起始单元格，如 {@code A5}
 * @param headerRow     表头所在行号（1 起）
 * @param columns       列定义
 * @param rows          数据行
 */
public record RenderRequest(byte[] templateBytes, String anchorCell, int headerRow,
                             List<ExportColumn> columns, List<ExportRow> rows) {

    public RenderRequest {
        // 防御性拷贝：模板字节来自调用方缓冲，直接持有会让渲染结果随对方复用而变
        templateBytes = templateBytes == null ? null : templateBytes.clone();
        if (templateBytes == null || templateBytes.length == 0) {
            throw new IllegalArgumentException("模板内容不能为空");
        }
        if (anchorCell == null || anchorCell.isBlank()) {
            throw new IllegalArgumentException("锚点单元格不能为空");
        }
        columns = columns == null ? List.of() : List.copyOf(columns);
        rows = rows == null ? List.of() : List.copyOf(rows);
    }

    /** 模板字节（每次都返回副本，调用方改返回值不会影响已构造的请求）。 */
    @Override
    public byte[] templateBytes() {
        return templateBytes == null ? null : templateBytes.clone();
    }
}
