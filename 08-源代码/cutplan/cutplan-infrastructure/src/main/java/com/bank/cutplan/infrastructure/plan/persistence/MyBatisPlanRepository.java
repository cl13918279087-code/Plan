package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.Optional;
import java.util.Objects;
import org.springframework.dao.DuplicateKeyException;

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
    public long insert(Plan plan, long operatorId) {
        Objects.requireNonNull(plan, "plan");
        PlanMapper.PlanRow row = PlanMapper.PlanRow.of(plan);
        try {
            mapper.insert(row, operatorId);
        } catch (DuplicateKeyException e) {
            // uk_plan_code 全局唯一：撞号是调用方（套用模板时指定的新编号）该看到的问题，
            // 不能变成 500。回填前抛，数据库也没落行，调用方拿到异常不会误用半成品。
            throw new BusinessException(ErrorCode.E20005, plan.planCode());
        }
        long id = row.id;
        plan.restoreIdentity(id, plan.status(), plan.planVersion());
        return id;
    }

    @Override
    public int updateCalendarId(Long planPk, Long calendarId, long operatorId) {
        // 入参不全不拼 SQL：calendar_id 列 NOT NULL，空值下去只会被数据库报成 500。
        Objects.requireNonNull(calendarId, "calendarId");
        if (planPk == null) {
            return 0;
        }
        return mapper.updateCalendarId(planPk, calendarId, operatorId);
    }

    @Override
    public int bumpVersion(Long planPk, long operatorId) {
        if (planPk == null) {
            return 0;
        }
        return mapper.bumpVersion(planPk, operatorId);
    }
}
