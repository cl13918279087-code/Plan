package com.bank.cutplan.shared.audit;

import java.time.YearMonth;

/**
 * 审计表分区维护端口（T-S4-07）。
 *
 * <p>审计表按月分区且没有默认分区：跨月前若没建好分区，审计写入会整体失败，
 * 而审计与业务同事务，一失败整笔业务跟着回滚。分区必须提前建。
 */
public interface AuditPartitionRepository {

    /**
     * 确保指定月份的分区存在。
     *
     * @param month 月份
     * @return true 表示这次真的建了分区，false 表示已存在
     */
    boolean ensurePartition(YearMonth month);
}
