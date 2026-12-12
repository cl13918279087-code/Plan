package com.bank.cutplan.task.domain.model;

/**
 * 时间变更的成因。审计与变更集据此区分「谁动了这个任务」。
 *
 * <p>为什么必须区分：撤销功能要能回答「这一步是我改的，还是系统连带推的」。
 * 若全记为 MANUAL，撤销时会把系统推导结果也当人工决策回滚，
 * 排程结果会莫名其妙地错。
 */
public enum ChangeCause {
    /** 人工直接编辑 */
    MANUAL,
    /** 依赖关系导致的连带推移 */
    CASCADE,
    /** 约束（SNET/MSO/MFO/FNLT）导致的调整 */
    CONSTRAINT,
    /** 导入产生的变更 */
    IMPORT,
    /** 撤销产生的变更（此类变更集不再进撤销栈） */
    UNDO
}
