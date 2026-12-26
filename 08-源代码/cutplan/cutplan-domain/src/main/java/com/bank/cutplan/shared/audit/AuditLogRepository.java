package com.bank.cutplan.shared.audit;

import java.util.Optional;

import java.util.Optional;

import java.util.Optional;

/**
 * 审计日志仓储端口。
 *
 * <p>为什么审计要独立成端口而不是各模块各写各的：审计是横切关注点，
 * 每个模块自己实现一遍，事后就会出现「这个操作记了，那个操作没记」，
 * 而没人说得清哪个更重要。
 *
 * <p>写入必须与业务变更在同一个事务里：审计与业务不同生共死，
 * 就会出现「业务失败但审计记成功」或「业务成功但审计丢了」的两种尴尬，
 * 两种都得靠事务绑定解决。
 */
public interface AuditLogRepository {

    /** 写一条审计记录。 */
    void write(AuditEntry entry);

    /**
     * 查某目标最近一次「改了某字段」的成功审计的操作人（切片 S-08e）。
     *
     * <p>约束操作人与锁定人不在 {@code sch_task} 里（无列），只能从只追加的审计表回溯：
     * 取该计划、该目标、成功记录中 {@code after_data} 含 {@code field} 键的最近一条。
     * 无记录返回空——调用方不得把「查不到」当成某个默认操作人。
     *
     * @param planId     计划主键
     * @param targetType 目标类型（任务为 {@code TASK}）
     * @param targetId   目标标识（任务主键字符串）
     * @param field      变更字段键（{@code constraint} / {@code timeLocked}）
     */
    Optional<Long> latestOperator(Long planId, String targetType, String targetId, String field);
}
