package com.bank.cutplan.shared.audit;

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
}
