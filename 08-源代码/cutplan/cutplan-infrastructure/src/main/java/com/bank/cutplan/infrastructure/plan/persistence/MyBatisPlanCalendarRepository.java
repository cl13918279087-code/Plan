package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 计划日历仓储的 MyBatis 实现（T-S2-09）。
 *
 * <p>排程要按计划的时区与工作时段推进时间，日历读不出来就只能算出一份
 * 「看起来对」的错结果——这类错误在现场要到投产当晚才会暴露。
 */
public class MyBatisPlanCalendarRepository implements PlanCalendarRepository {

    private final PlanCalendarMapper mapper;

    public MyBatisPlanCalendarRepository(PlanCalendarMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public Optional<PlanCalendar> findById(Long calendarId) {
        if (calendarId == null) {
            return Optional.empty();
        }
        PlanCalendarMapper.CalendarRow row = mapper.findById(calendarId);
        return row == null ? Optional.empty() : Optional.of(row.toDomain());
    }

    @Override
    public List<PlanCalendar> findByPlan(Long planId) {
        if (planId == null) {
            return List.of();
        }
        List<PlanCalendar> result = new ArrayList<>();
        for (PlanCalendarMapper.CalendarRow row : mapper.findByPlan(planId)) {
            result.add(row.toDomain());
        }
        return result;
    }
}
