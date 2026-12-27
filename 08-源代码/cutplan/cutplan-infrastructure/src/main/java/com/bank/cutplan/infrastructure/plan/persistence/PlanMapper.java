package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.sql.Timestamp;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 计划读取（T-S1-09 需要它做状态闸门与日历来源）。
 *
 * <p>只做读：计划的写入口属于计划管理模块（F-4.9 之外的独立流程），
 * 这里提前塞写方法只会让两个模块互相踩。
 */
@Mapper
public interface PlanMapper {

    /** 取一行计划。含 remark 与 plan_version，供状态闸门和并发协商用。 */
    // 列名显式起别名：不依赖全局 mapUnderscoreToCamelCase 开关，
    // 免得别人改一行 yml 就把这里静默置空
    @Select("SELECT id AS id, plan_code AS planCode, plan_name AS planName,"
        + " batch_no AS batchNo, cutover_start AS cutoverStart,"
        + " cutover_finish AS cutoverFinish, calendar_id AS calendarId,"
        + " status AS status, plan_version AS planVersion, remark AS remark"
        + " FROM plan WHERE id = #{id} AND deleted_at IS NULL")
    PlanRow findById(@Param("id") Long id);

    /**
     * 结构代次自增（L-80 修复：依赖变更后必须推进，否则拓扑序缓存永不失效）。
     *
     * <p>写成 {@code plan_version + 1} 而非写入一个算好的值：并发两实例同时改依赖时，
     * 「读-算-写」会丢一次自增，而自增丢了就等于缓存键没变、旧拓扑序继续被复用。
     */
    @Update("UPDATE plan SET plan_version = plan_version + 1,"
        + " updated_at = now(), updated_by = #{operatorId}"
        + " WHERE id = #{id} AND deleted_at IS NULL")
    int bumpVersion(@Param("id") Long id, @Param("operatorId") long operatorId);

    /**
     * 回写计划默认日历（S-20b3b2a：实例化「插 plan 占位 → 插日历 → 回写」第三跳）。
     *
     * <p>只改 {@code calendar_id}：不动 {@code plan_version}（日历挂接不改变依赖图，
     * 拓扑序缓存无须失效），也不碰状态与窗口。已软删的行不更新，返回 0 由调用方报 E20002。
     */
    @Update("UPDATE plan SET calendar_id = #{calendarId},"
        + " updated_at = now(), updated_by = #{operatorId}"
        + " WHERE id = #{id} AND deleted_at IS NULL")
    int updateCalendarId(@Param("id") Long id, @Param("calendarId") Long calendarId,
                         @Param("operatorId") long operatorId);

    /**
     * 插入一行计划（S-20b3a）。
     *
     * <p>{@code status} 由调用方固定为 {@code DRAFT}、{@code plan_version} 写 0、
     * {@code numbering_scope} 走表默认 {@code GLOBAL}（约束 {@code ck_plan_numbering} 只允许它）。
     */
    @Insert("INSERT INTO plan (plan_code, plan_name, batch_no, cutover_start, cutover_finish,"
        + " calendar_id, status, plan_version, remark, created_by, updated_by)"
        + " VALUES (#{row.planCode}, #{row.planName}, #{row.batchNo}, #{row.cutoverStart},"
        + " #{row.cutoverFinish}, #{row.calendarId}, #{row.status}, #{row.planVersion},"
        + " #{row.remark}, #{operatorId}, #{operatorId})")
    @Options(useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insert(@Param("row") PlanRow row, @Param("operatorId") long operatorId);

    /** 扁平行载体。 */
    class PlanRow {
        public Long id;
        public String planCode;
        public String planName;
        public String batchNo;
        public Timestamp cutoverStart;
        public Timestamp cutoverFinish;
        public Long calendarId;
        public String status;
        public Long planVersion;
        public String remark;

        /** 从聚合根取插值（仅写入口用；id 不参与插入）。 */
        public static PlanRow of(Plan plan) {
            PlanRow row = new PlanRow();
            row.planCode = plan.planCode();
            row.planName = plan.planName();
            row.batchNo = plan.batchNo();
            row.cutoverStart = Timestamp.from(plan.cutoverWindow().start());
            row.cutoverFinish = Timestamp.from(plan.cutoverWindow().finish());
            row.calendarId = plan.calendarId();
            row.status = plan.status().name();
            row.planVersion = plan.planVersion();
            row.remark = plan.remark();
            return row;
        }

        public Plan toDomain() {
            Plan plan = Plan.create(planCode, planName, batchNo,
                TimeRange.of(cutoverStart.toInstant(), cutoverFinish.toInstant()), calendarId);
            plan.restoreIdentity(id, PlanStatus.valueOf(status),
                planVersion == null ? 0L : planVersion);
            plan.changeRemark(remark);
            return plan;
        }
    }

}
