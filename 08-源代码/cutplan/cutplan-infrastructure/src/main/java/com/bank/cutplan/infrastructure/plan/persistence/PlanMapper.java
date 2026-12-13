package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.sql.Timestamp;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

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
