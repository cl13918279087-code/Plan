package com.bank.cutplan.task.domain.model;

/**
 * 任务执行状态。
 *
 * <p>与排程状态（是否被锁定/冲突）分开：这是业务口径的「做到哪了」，
 * 由人推进；排程结果不写回这里，否则系统重算会把人工进度冲掉。
 */
public enum TaskStatus {
    NOT_STARTED,
    IN_PROGRESS,
    DONE,
    BLOCKED,
    CANCELLED;

    /** 终态：不再参与排程推送，改时间需二次确认（I-12）。 */
    public boolean isTerminal() {
        return this == DONE || this == CANCELLED;
    }
}
