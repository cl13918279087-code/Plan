package com.bank.cutplan.plan.domain;

/**
 * 计划成员角色。权限判定只认这四档，不额外造「临时编辑」之类的中间态——
 * 中间态一旦出现，审计里就说不清"谁有权在什么时候改了什么"。
 */
public enum PlanRole {
    /** 计划负责人：可发布基线、可撤销基线、可删计划 */
    OWNER,
    /** 编辑者：可改任务与依赖，不可发布/撤销基线 */
    EDITOR,
    /** 只读 */
    VIEWER,
    /** 审计：只读 + 可看审计日志 */
    AUDITOR;

    /** 是否具备结构编辑权。 */
    public boolean canEditStructure() {
        return this == OWNER || this == EDITOR;
    }

    /** 是否可发布或撤销基线（DD-6 要求管理员级操作）。 */
    public boolean canManageBaseline() {
        return this == OWNER;
    }
}