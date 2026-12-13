package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.plan.domain.PlanCalendar;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;

/**
 * 计划日历读取（T-S2-09 排程需要真实日历）。
 *
 * <p>只做读：日历的增删改属于计划管理模块（独立流程），
 * 在排程侧开放写入口只会让两个模块互相踩。
 */
@Mapper
public interface PlanCalendarMapper {

    /** 按主键取一行日历。 */
    @Select("SELECT id AS id, plan_id AS planId, cal_name AS calName,"
        + " day_minutes AS dayMinutes, work_week AS workWeek,"
        + " work_periods AS workPeriods, holidays AS holidays"
        + " FROM plan_calendar WHERE id = #{id}")
    @Results(id = "planCalendar", value = {
        @Result(column = "workWeek", property = "workWeek",
            typeHandler = IntegerListArrayTypeHandler.class),
        @Result(column = "workPeriods", property = "workPeriods",
            typeHandler = WorkPeriodListJsonTypeHandler.class),
        @Result(column = "holidays", property = "holidays",
            typeHandler = LocalDateListArrayTypeHandler.class)
    })
    CalendarRow findById(@Param("id") Long id);

    /** 某计划的全部日历，按 id 升序。 */
    @Select("SELECT id AS id, plan_id AS planId, cal_name AS calName,"
        + " day_minutes AS dayMinutes, work_week AS workWeek,"
        + " work_periods AS workPeriods, holidays AS holidays"
        + " FROM plan_calendar WHERE plan_id = #{planId} ORDER BY id")
    @Results(id = "planCalendarList", value = {
        @Result(column = "workWeek", property = "workWeek",
            typeHandler = IntegerListArrayTypeHandler.class),
        @Result(column = "workPeriods", property = "workPeriods",
            typeHandler = WorkPeriodListJsonTypeHandler.class),
        @Result(column = "holidays", property = "holidays",
            typeHandler = LocalDateListArrayTypeHandler.class)
    })
    List<CalendarRow> findByPlan(@Param("planId") Long planId);

    /** 扁平行载体。 */
    class CalendarRow {
        public Long id;
        public Long planId;
        public String calName;
        public Integer dayMinutes;
        public List<Integer> workWeek;
        public List<com.bank.cutplan.plan.domain.WorkPeriod> workPeriods;
        public List<LocalDate> holidays;

        /** 还原成领域对象。 */
        public PlanCalendar toDomain() {
            PlanCalendar calendar = PlanCalendar.create(planId, calName,
                dayMinutes == null ? PlanCalendar.MAX_DAY_MINUTES : dayMinutes,
                workWeek == null ? List.of() : workWeek,
                workPeriods == null ? List.of() : workPeriods,
                holidays == null ? List.of() : holidays);
            calendar.restoreIdentity(id);
            return calendar;
        }
    }
}
