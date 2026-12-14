package com.bank.cutplan.io.domain.model;

/**
 * 导入差异的动作（T-S4-05）。
 *
 * <p>三策略只改「对同一份差异怎么处理」，不改差异本身的算法：
 * 差异永远是「文件 vs 库里现有任务」的对照结果，
 * SKIP / UPDATE / REPLACE 决定的是这份差异落到库里时怎么做。
 */
public enum ImportAction {

    /** 新增：文件里有、库里没有。 */
    CREATE,

    /** 更新：文件与库里都有，但字段有差异。 */
    UPDATE,

    /** 忽略：文件与库里完全一致（或在 SKIP 策略下不处理）。 */
    IGNORE,

    /** 删除：只在 REPLACE 策略下出现——文件里没有、库里有。 */
    DELETE
}
