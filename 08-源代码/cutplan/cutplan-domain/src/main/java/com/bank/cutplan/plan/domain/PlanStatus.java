package com.bank.cutplan.plan.domain;

/**
 * 计划生命周期状态。
 *
 * <p>状态推进是单向的：DRAFT → REVIEW → APPROVED → ARCHIVED。
 * 只有 DRAFT 与 REVIEW 可改结构；APPROVED 之后要改必须走基线撤销流程
 * （DD-6：管理员 + 必填理由 + 审计），这不是界面层的软约束，
 * 而是防止「已批复的计划被悄悄改掉、事后对不上”的唯一手段。
 */
public enum PlanStatus {
    DRAFT,
    REVIEW,
    APPROVED,
    ARCHIVED;

    /** 是否允许结构性变更（增删改任务、改依赖）。 */
    public boolean allowsStructuralChange() {
        return this == DRAFT || this == REVIEW;
    }
}
