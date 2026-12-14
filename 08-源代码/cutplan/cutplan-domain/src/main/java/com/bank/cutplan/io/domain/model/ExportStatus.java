package com.bank.cutplan.io.domain.model;

/**
 * 导出任务状态（T-S4-03）。
 *
 * <p>{@code PENDING → RENDERING → SUCCEEDED / FAILED}。
 * 没有「重试中」这一态：导出失败基本是模板或数据的问题，
 * 重试一万次也是同样的错，不如直接失败让用户看到原因。
 */
public enum ExportStatus {

    /** 已创建，等待渲染。 */
    PENDING,

    /** 正在渲染。 */
    RENDERING,

    /** 渲染完成，文件已上传。 */
    SUCCEEDED,

    /** 渲染失败。 */
    FAILED
}
