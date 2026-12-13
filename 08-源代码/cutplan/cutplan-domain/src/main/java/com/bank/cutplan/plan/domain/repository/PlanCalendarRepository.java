package com.bank.cutplan.plan.domain.repository;

import com.bank.cutplan.plan.domain.PlanCalendar;
import java.util.List;
import java.util.Optional;

/**
 * 计划日历仓储端口（domain 侧定义，infrastructure 实现）。
 *
 * <p>排程必须拿到真实日历：同一个「120 分钟工期」在 7×24 日历与「工作日 9:00–12:00、
 * 13:00–18:00」日历下落在完全不同的结束时刻。不读日历的排程结果在现场是没法用的。
 *
 * <p>只暴露「按 id 取」「按计划取」两种查询：日历是计划级的配置，
 * 按 id 取是为了任务上的 {@code calendar_id} 指向别的计划的日历时也能取到。
 */
public interface PlanCalendarRepository {

    /** 按主键取；不存在返回空。 */
    Optional<PlanCalendar> findById(Long calendarId);

    /** 某计划的全部日历（含计划默认日历），按 id 升序。 */
    List<PlanCalendar> findByPlan(Long planId);
}
