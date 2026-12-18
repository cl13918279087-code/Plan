package com.bank.cutplan.adapter.web.plan;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.repository.PlanListRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.BusinessException;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 计划只读查询接口。
 *
 * <p>列表（{@code GET /plans}）只返回调用者参与的计划，并强制分页：不接受 “查全部” 参数，
 * 也不提供忽略成员过滤的口子。未携带有效身份直接拒，不做 “匿名也能看列表” 的兜底。
 *
 * <p>详情本身的越权由 {@code PlanAccessInterceptor} 拦：请求者必须是该计划成员。
 * 列表路径没有 planId，拦截器不参与判定，过滤条件写在 SQL 里。
 */
@RestController
@RequestMapping("/api/v1/plans")
public class PlanQueryController {

    private final PlanRepository planRepository;
    private final PlanListRepository planListRepository;

    public PlanQueryController(PlanRepository planRepository,
                               PlanListRepository planListRepository) {
        this.planRepository = planRepository;
        this.planListRepository = planListRepository;
    }

    /**
     * 我参与的计划（D-13）。
     *
     * <p>分页从上页开始共 1 页（与甘特接口一致），size 上限 100：计划数量级远小于任务，
     * 放太宽只是给前端一次拉全表的机会。
     */
    @GetMapping
    public ApiResponse<PlanPage> list(
        @RequestParam(defaultValue = "1") @Min(1) int page,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
        @RequestHeader(value = "X-User-Id", required = false) String userId) {
        long uid = parseUser(userId);
        if (uid <= 0) {
            // 没有身份是「没登录」，不是「没这个计划的权限」。早先复用 E10003 会让
            // 匿名单看到「无该计划的查看权限」，前端不会引导重新登录。
            throw new BusinessException(ErrorCode.E10002);
        }
        int offset = (page - 1) * size;
        List<PlanSummaryVO> items = planListRepository.findByMember(uid, offset, size)
            .stream().map(PlanSummaryVO::of).toList();
        long total = planListRepository.countByMember(uid);
        return ApiResponse.ok(new PlanPage(total, items), TraceIdFilter.current());
    }

    @GetMapping("/{planId}")
    public ApiResponse<PlanDetailVO> detail(@PathVariable Long planId) {
        Plan plan = planRepository.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        return ApiResponse.ok(PlanDetailVO.of(plan), TraceIdFilter.current());
    }

    /** 分页体：与任务列表同形状（total + items），前端不用为两种列表写两套解包。 */
    public record PlanPage(long total, List<PlanSummaryVO> items) {
    public PlanPage {
        items = items == null ? List.of() : List.copyOf(items);
    }
    }

    /** 列表行：比详情少了 calendarId / planVersion，多了「我的角色」。 */
    public record PlanSummaryVO(Long id, String planCode, String planName, String batchNo,
                                String cutoverStart, String cutoverFinish,
                                String status, String role) {

        static PlanSummaryVO of(PlanListRepository.PlanSummary s) {
            return new PlanSummaryVO(s.id(), s.planCode(), s.planName(), s.batchNo(),
                s.cutoverStart() == null ? null : s.cutoverStart().toString(),
                s.cutoverFinish() == null ? null : s.cutoverFinish().toString(),
                s.status(), s.role());
        }
    }

    /** 身份头解不开就当没带：返回 0，由上面统一拒，不把解析异常泄给调用方。 */
    private static long parseUser(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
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
