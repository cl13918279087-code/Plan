package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.plan.domain.PlanCalendar;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Options;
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

    /**
     * 插入一行日历并回填主键（S-20b3b1）。
     *
     * <p>{@code work_periods} 是 jsonb 列：参数直接绑字符串时 PostgreSQL 报
     * 「column is of type jsonb but expression is of type character varying」，故显式 CAST。
     * {@code work_week} / {@code holidays} 由类型处理器绑定成数组，无需 CAST。
     */
    @Insert("INSERT INTO plan_calendar (plan_id, cal_name, day_minutes, work_week,"
        + " work_periods, holidays, created_by, updated_by)"
        + " VALUES (#{row.planId}, #{row.calName}, #{row.dayMinutes},"
        + " #{row.workWeek,typeHandler=com.bank.cutplan.infrastructure.plan.persistence"
        + ".IntegerListArrayTypeHandler},"
        + " CAST(#{row.workPeriods,typeHandler=com.bank.cutplan.infrastructure.plan"
        + ".persistence.WorkPeriodListJsonTypeHandler} AS jsonb),"
        + " #{row.holidays,typeHandler=com.bank.cutplan.infrastructure.plan.persistence"
        + ".LocalDateListArrayTypeHandler}, #{operatorId}, #{operatorId})")
    @Options(useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insert(@Param("row") CalendarRow row, @Param("operatorId") long operatorId);

    /** 扁平行载体。 */
    class CalendarRow {
        public Long id;
        public Long planId;
        public String calName;
        public Integer dayMinutes;
        public List<Integer> workWeek;
        public List<com.bank.cutplan.plan.domain.WorkPeriod> workPeriods;
        public List<LocalDate> holidays;

        /** 从聚合根取插值（仅写入口用；id 不参与插入）。 */
        public static CalendarRow of(PlanCalendar calendar) {
            CalendarRow row = new CalendarRow();
            row.planId = calendar.planId();
            row.calName = calendar.calName();
            row.dayMinutes = calendar.dayMinutes();
            row.workWeek = new ArrayList<>(calendar.workWeek());
            row.workPeriods = new ArrayList<>(calendar.workPeriods());
            row.holidays = new ArrayList<>(calendar.holidays());
            return row;
        }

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
