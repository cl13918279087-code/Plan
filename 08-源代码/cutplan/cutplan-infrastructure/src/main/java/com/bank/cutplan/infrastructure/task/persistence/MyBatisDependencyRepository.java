package com.bank.cutplan.infrastructure.task.persistence;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import org.apache.ibatis.exceptions.PersistenceException;

/**
 * 依赖仓储的 MyBatis 实现（T-S2-01）。
 *
 * <p>重复依赖的最终裁判是数据库唯一约束 {@code uk_dep}，这里把 PostgreSQL 的
 * 唯一键违反（SQLSTATE 23505）翻译成业务错误码 E30303。为什么不先查再插：
 * 两个人同时给同一对任务加依赖时，先查后插都会查不到，然后双双插入，
 * 唯一约束才是那把真正关得上的门。
 */
public class MyBatisDependencyRepository implements DependencyRepository {

    /** PostgreSQL 唯一键违反。 */
    private static final String UNIQUE_VIOLATION = "23505";

    /** 依赖是结构数据，操作人留待接入身份后补齐（与 T-S1 阶段 task.created_by 处理一致）。 */
    private static final long SYSTEM_USER = 0L;

    private final DependencyMapper mapper;

    public MyBatisDependencyRepository(DependencyMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public List<Dependency> findByPlan(Long planId) {
        return toDomain(mapper.findByPlan(planId));
    }

    @Override
    public List<Dependency> findBySuccessor(Long planId, Long taskPk) {
        return toDomain(mapper.findBySuccessor(planId, taskPk));
    }

    @Override
    public List<Dependency> findByPredecessor(Long planId, Long taskPk) {
        return toDomain(mapper.findByPredecessor(planId, taskPk));
    }

    @Override
    public void save(Dependency dep) {
        DependencyMapper.DependencyRow row = new DependencyMapper.DependencyRow();
        row.planId = dep.planId();
        row.predecessorId = dep.predecessorId();
        row.successorId = dep.successorId();
        row.depType = dep.depType();
        row.lagMinutes = dep.lagMinutes();
        row.createdBy = SYSTEM_USER;
        try {
            mapper.insert(row);
        } catch (PersistenceException e) {
            if (isUniqueViolation(e)) {
                throw new BusinessException(ErrorCode.E30303);
            }
            throw e;
        }
    }

    @Override
    public boolean exists(Long planId, Long predecessorId, Long successorId) {
        return mapper.countByEnds(planId, predecessorId, successorId) > 0;
    }

    @Override
    public int delete(Long planId, Long predecessorId, Long successorId) {
        return mapper.deleteByEnds(planId, predecessorId, successorId);
    }

    @Override
    public int deleteByTaskIds(Long planId, Collection<Long> taskPks) {
        if (taskPks == null || taskPks.isEmpty()) {
            return 0;
        }
        return mapper.deleteByTaskIds(planId, taskPks);
    }

    private static List<Dependency> toDomain(List<DependencyMapper.DependencyRow> rows) {
        List<Dependency> out = new ArrayList<>(rows.size());
        for (DependencyMapper.DependencyRow row : rows) {
            out.add(row.toDomain());
        }
        return out;
    }

    /** MyBatis 会把驱动异常层层包起来，SQLSTATE 藏在最内层。 */
    private static boolean isUniqueViolation(Throwable e) {
        Throwable cur = e;
        while (cur != null) {
            if (cur instanceof java.sql.SQLException) {
                java.sql.SQLException se = (java.sql.SQLException) cur;
                if (UNIQUE_VIOLATION.equals(se.getSQLState())) {
                    return true;
                }
            }
            cur = cur.getCause();
        }
        return false;
    }
}
