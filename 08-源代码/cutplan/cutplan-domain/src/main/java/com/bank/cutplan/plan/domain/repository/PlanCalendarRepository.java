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

    /**
     * 新建日历并回填主键（S-20b3b1：套用模板实例化要把模板的默认日历在新计划下重建）。
     *
     * <p>只用 {@code create} 造出来的对象 identity 为空，不落库就没有 id；
     * 而 {@code plan.calendar_id} 要指向它，所以必须先插日历、拿回主键。
     * {@code planId} 必须已落库（表上 {@code plan_id} 有外键指向 {@code plan}）。
     *
     * @param calendar   待落库日历（id 为空）
     * @param operatorId 创建人
     * @return 新日历主键（同时回填 {@code calendar} 的身份）
     */
    default long insert(PlanCalendar calendar, long operatorId) {
        // 默认实现故意失败（同 PlanRepository.insert）：只读替身不必实现写入口，
        // 生产实现漏掉它时必须当场炸，而不是返回 0 被当成「日历建好了」。
        throw new UnsupportedOperationException("该实现未支持日历创建：" + getClass().getName());
    }
}
