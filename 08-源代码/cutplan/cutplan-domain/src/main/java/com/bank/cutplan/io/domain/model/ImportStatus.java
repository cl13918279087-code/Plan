package com.bank.cutplan.io.domain.model;

/**
 * 导入任务状态（T-S4-04）。
 */
public enum ImportStatus {

    /** 已创建，文件还没解析。 */
    PENDING,

    /** 正在解析。 */
    PARSING,

    /** 解析完成，已生成差异预览，等待用户确认。 */
    PREVIEW,

    /** 已应用。 */
    APPLIED,

    /** 失败。 */
    FAILED
}
