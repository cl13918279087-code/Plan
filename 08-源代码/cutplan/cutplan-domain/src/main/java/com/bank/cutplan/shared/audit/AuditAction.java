package com.bank.cutplan.shared.audit;

/**
 * 审计动作（T-S2-10）。
 *
 * <p>「模块 + 动作」两段式：模块回答「改的是哪一块」，动作回答「做了什么」。
 * 只记动作不记模块，事后翻审计日志时要靠猜。
 *
 * <p>动作名会直接落库（{@code audit_log.action}），改名等于换掉历史语义，
 * 所以已经用过的名字不要改，要新增就新增一个枚举值。
 */
public enum AuditAction {

    /** 排程重算应用 */
    RESCHEDULE("SCHEDULE", "RESCHEDULE"),

    /** 撤销回退 */
    UNDO("SCHEDULE", "UNDO"),

    /** 基线发布 / 撤销 */
    BASELINE("BASELINE", "BASELINE"),

    /** 任务新建 / 更新 / 删除 */
    TASK_CHANGE("TASK", "TASK_CHANGE"),

    /** 导入应用 */
    IMPORT("IO", "IMPORT"),

    /** 导出发起 */
    EXPORT("IO", "EXPORT"),

    /**
     * 请求被业务规则拒绝（T-S4-07）。
     *
     * <p>失败也要有审计：只记成功就等于只记「做了什么」，记不下「谁试图做什么但没成」——
     * 而后者往往才是追责与排查时真正要看的那一半。
     */
    REQUEST_FAILED("SYSTEM", "REQUEST_FAILED"),

    /** 用户姓名维护页改名（切片 S-39a2；改后 source 固定 MANUAL） */
    USER_CHANGE("USER", "USER_CHANGE");

    private final String module;
    private final String action;

    AuditAction(String module, String action) {
        this.module = module;
        this.action = action;
    }

    /** 所属模块，落库到 {@code audit_log.module}。 */
    public String module() {
        return module;
    }

    /** 动作名，落库到 {@code audit_log.action}。 */
    public String action() {
        return action;
    }
}
