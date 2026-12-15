package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.plan.domain.PlanRole;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import java.util.Optional;

/**
 * 计划成员仓储实现（T-S4-05）。
 */
public class MyBatisPlanMemberRepository implements PlanMemberRepository {

    private final PlanMemberMapper mapper;

    public MyBatisPlanMemberRepository(PlanMemberMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<PlanRole> findRole(long planId, long userId) {
        return Optional.ofNullable(mapper.toRole(mapper.findRole(planId, userId)));
    }
}
