package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import java.util.Optional;
import java.util.Objects;

/**
 * 计划仓储实现：读一行、还原聚合根；唯一的写路径是结构代次自增
 * （计划本身的维护入口不在本模块，见 {@link PlanMapper} 注释）。
 */
public class MyBatisPlanRepository implements PlanRepository {

    private final PlanMapper mapper;

    public MyBatisPlanRepository(PlanMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public Optional<Plan> findById(Long planPk) {
        if (planPk == null) {
            return Optional.empty();
        }
        PlanMapper.PlanRow row = mapper.findById(planPk);
        return row == null ? Optional.empty() : Optional.of(row.toDomain());
    }

    @Override
    public int bumpVersion(Long planPk, long operatorId) {
        if (planPk == null) {
            return 0;
        }
        return mapper.bumpVersion(planPk, operatorId);
    }
}
