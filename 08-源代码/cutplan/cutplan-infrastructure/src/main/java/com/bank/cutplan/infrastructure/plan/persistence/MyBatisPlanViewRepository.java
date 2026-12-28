package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.plan.domain.PlanView;
import com.bank.cutplan.plan.domain.repository.PlanViewRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 我的视图仓储的 MyBatis 实现（S-30c）。
 *
 * <p>{@code criteria} 原样存、原样读，不在这里解析（解析属应用层/前端约定）。
 */
@Component
public class MyBatisPlanViewRepository implements PlanViewRepository {

    private final PlanViewMapper mapper;

    public MyBatisPlanViewRepository(PlanViewMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<PlanView> listByOwner(long planId, long ownerId) {
        return mapper.listByOwner(planId, ownerId).stream()
            .map(MyBatisPlanViewRepository::toDomain)
            .toList();
    }

    @Override
    public Optional<PlanView> findByOwnerAndName(long planId, long ownerId, String name) {
        return Optional.ofNullable(mapper.findByOwnerAndName(planId, ownerId, name))
            .map(MyBatisPlanViewRepository::toDomain);
    }

    @Override
    public PlanView insert(PlanView view, long operatorId) {
        PlanViewMapper.PlanViewRow row = new PlanViewMapper.PlanViewRow();
        row.planId = view.planId();
        row.ownerId = view.ownerId();
        row.viewName = view.name();
        row.criteria = view.criteria();
        mapper.insert(row, operatorId);
        return PlanView.restore(row.id, view.planId(), view.ownerId(), view.name(), view.criteria());
    }

    @Override
    public int updateCriteria(long id, long ownerId, String criteria, long operatorId) {
        return mapper.updateCriteria(id, ownerId, criteria, operatorId);
    }

    @Override
    public int softDelete(long id, long ownerId, long operatorId) {
        return mapper.softDelete(id, ownerId, operatorId);
    }

    private static PlanView toDomain(PlanViewMapper.PlanViewRow row) {
        return PlanView.restore(row.id, row.planId, row.ownerId, row.viewName, row.criteria);
    }
}