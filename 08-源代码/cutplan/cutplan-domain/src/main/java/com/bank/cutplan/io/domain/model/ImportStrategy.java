package com.bank.cutplan.io.domain.model;

/**
 * 导入覆盖策略（T-S4-04，设计 §5.9.3）。
 *
 * <p>三选一，<b>必须显式选择</b>，默认不覆盖：
 * <ul>
 *   <li>{@link #SKIP}：已存在的编号跳过，只插入新行</li>
 *   <li>{@link #UPDATE}：已存在的编号更新非空字段（空单元格不覆盖，避免抹掉数据）</li>
 *   <li>{@link #REPLACE}：以文件为准，文件里没出现的任务标记删除
 *       （<b>高危</b>：仅管理员可用，需二次确认 + 自动备份）</li>
 * </ul>
 */
public enum ImportStrategy {

    /** 只插入，不动已有任务。 */
    SKIP,

    /** 更新非空字段。 */
    UPDATE,

    /** 以文件为准（仅管理员）。 */
    REPLACE
}
