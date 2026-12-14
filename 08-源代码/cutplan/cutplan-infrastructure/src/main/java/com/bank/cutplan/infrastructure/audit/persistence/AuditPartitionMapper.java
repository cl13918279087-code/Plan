package com.bank.cutplan.infrastructure.audit.persistence;

import java.time.LocalDate;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 审计表分区维护（T-S4-07）。
 *
 * <p>真正的建表动作在数据库函数 {@code ensure_audit_partition()} 里：
 * 分区表不能用普通 DDL 参数化，只能由数据库侧拼语句执行，
 * 放在 SQL 侧才不用在 Java 里拼表名（拼错了就是注入）。
 */
@Mapper
public interface AuditPartitionMapper {

    @Select("SELECT ensure_audit_partition(#{month})")
    Boolean ensurePartition(@Param("month") LocalDate month);
}
