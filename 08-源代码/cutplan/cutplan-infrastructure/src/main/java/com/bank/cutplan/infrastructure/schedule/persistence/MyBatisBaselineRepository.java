package com.bank.cutplan.infrastructure.schedule.persistence;

import com.bank.cutplan.schedule.domain.model.Baseline;
import com.bank.cutplan.schedule.domain.repository.BaselineRepository;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * 基线仓储的 MyBatis 实现（T-S4-06）。
 */
@Repository
public class MyBatisBaselineRepository implements BaselineRepository {

    private final BaselineMapper mapper;

    public MyBatisBaselineRepository(BaselineMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<Baseline> findActive(long planId) {
        return Optional.ofNullable(mapper.findActive(planId)).map(BaselineMapper.BaselineRow::toDomain);
    }

    @Override
    public int nextBaselineNo(long planId) {
        return mapper.nextBaselineNo(planId);
    }

    @Override
    public Baseline insert(Baseline baseline) {
        BaselineMapper.BaselineRow row = BaselineMapper.BaselineRow.of(baseline);
        mapper.insert(row);
        // 自增主键由 MyBatis 回填到 row.id；再还原成领域对象，避免调用方拿到没有 id 的副本
        return row.toDomain();
    }

    @Override
    public int revoke(long baselineId, long operatorId, Instant at, String reason) {
        return mapper.revoke(baselineId, operatorId, at.atOffset(ZoneOffset.UTC), reason);
    }

    @Override
    public List<Baseline> listByPlan(long planId) {
        return mapper.listByPlan(planId).stream()
            .map(BaselineMapper.BaselineRow::toDomain)
            .toList();
    }
}
