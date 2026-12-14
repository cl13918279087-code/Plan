package com.bank.cutplan.integration.domain.model;

/**
 * 外部系统标识（T-S5-01）。
 *
 * <p>熔断状态、日志、错误提示都按系统区分，用枚举而不是字符串：
 * 字符串拼错不会编译失败，等到线上"某个系统的熔断永远不生效"才发现。
 */
public enum ExternalSystem {

    /** 变更单系统（ITSM）：取单、回写。 */
    CHANGE_TICKET("变更单系统"),

    /** 组织人员目录：按工号取姓名/部门。 */
    ORG_DIRECTORY("组织人员系统"),

    /** 消息推送：IM / 短信 / 邮件。 */
    MESSAGE_PUSH("消息推送平台");

    private final String displayName;

    ExternalSystem(String displayName) {
        this.displayName = displayName;
    }

    /** 中文名，用于错误提示与告警文案。 */
    public String displayName() {
        return displayName;
    }
}