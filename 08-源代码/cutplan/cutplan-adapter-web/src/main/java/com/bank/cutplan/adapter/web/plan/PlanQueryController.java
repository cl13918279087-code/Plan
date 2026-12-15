package com.bank.cutplan.adapter.web.plan;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.BusinessException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 计划只读查询接口。
 *
 * <p>只开详情，不开列表：列表要按「我参与的计划」过滤并分页，属计划管理流程，
 * 随手写一个 {@code SELECT * FROM plan} 会变成越权读全行计划的口子。
 *
 * <p>详情本身的越权由 {@code PlanAccessInterceptor} 拦：请求者必须是该计划成员。
 */
@RestController
@RequestMapping("/api/v1/plans")
public class PlanQueryController {

    private final PlanRepository planRepository;

    public PlanQueryController(PlanRepository planRepository) {
        this.planRepository = planRepository;
    }

    @GetMapping("/{planId}")
    public ApiResponse<PlanDetailVO> detail(@PathVariable Long planId) {
        Plan plan = planRepository.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        return ApiResponse.ok(PlanDetailVO.of(plan), TraceIdFilter.current());
    }

    /** 前端 PlanVO 的只读子集：只给界面要显示的字段，不外露审计与删除标记。 */
    public record PlanDetailVO(Long id, String planCode, String planName, String batchNo,
                               String cutoverStart, String cutoverFinish,
                               Long calendarId, String status, long planVersion) {

        static PlanDetailVO of(Plan plan) {
            return new PlanDetailVO(
                plan.id(), plan.planCode(), plan.planName(), plan.batchNo(),
                plan.cutoverWindow() == null || plan.cutoverWindow().start() == null
                    ? null : plan.cutoverWindow().start().toString(),
                plan.cutoverWindow() == null || plan.cutoverWindow().finish() == null
                    ? null : plan.cutoverWindow().finish().toString(),
                plan.calendarId(), plan.status().name(), plan.planVersion());
        }
    }
}
