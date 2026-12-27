package com.bank.cutplan.adapter.web.plan;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.application.plan.TemplatePlanCreationService;
import com.bank.cutplan.task.domain.model.TimeRange;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 计划模板接口（需求 V2.0 · 4.22，切片 S-20b3b2b3c）。
 *
 * <p>本片只做「套用模板建计划」：{@code POST /api/v1/plan-templates/{templateKey}/instantiate}。
 * 模板列表/详情与前端建计划向导见 S-20c，不在这里顺手加。
 *
 * <p>口径：
 * <ul>
 *   <li><b>整链同事务</b>：控制器只调 {@link TemplatePlanCreationService} 一次，
 *       由它在一个事务里跑完「计划+日历 / 任务树 / 依赖·成员·字段」三段；
 *       控制器自己连调三段会变成三个独立事务，半成品计划会留在库里。</li>
 *   <li><b>窗口必填</b>：{@code start}/{@code finish} 缺失由 Bean Validation 拦成 400，
 *       不在这里兜默认值——默认窗口是业务口径，不该由 Web 层发明。</li>
 *   <li><b>窗口反了照抛</b>：{@code start > finish} 由 {@link TimeRange#of} 抛
 *       {@code E30226}，不在这里预先比较成另一套错误码。</li>
 *   <li><b>操作人身份头</b>：与基线/排程接口同口径，{@code X-User-Id} 缺失或非数字退 0。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/plan-templates")
public class PlanTemplateController {

    private final TemplatePlanCreationService creationService;

    public PlanTemplateController(TemplatePlanCreationService creationService) {
        this.creationService = creationService;
    }

    /** 套用模板最新未删版本建一个新计划（4.22）。 */
    @PostMapping("/{templateKey}/instantiate")
    public ApiResponse<TemplatePlanCreationService.CreationResult> instantiate(
        @PathVariable String templateKey,
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @Valid @RequestBody InstantiateRequest req) {
        TimeRange window = TimeRange.of(req.start(), req.finish());
        TemplatePlanCreationService.CreationResult result = creationService.instantiate(
            templateKey, req.newPlanCode(), req.newPlanName(), req.batchNo(), window,
            parseUser(userId));
        return ApiResponse.ok(result, TraceIdFilter.current());
    }

    private static long parseUser(String userId) {
        if (userId == null || userId.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(userId.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** 套用模板建计划请求：新计划编号/名称/批次与新投产窗口。 */
    public record InstantiateRequest(
        @NotBlank @Size(max = 32) String newPlanCode,
        @NotBlank @Size(max = 200) String newPlanName,
        @NotBlank @Size(max = 64) String batchNo,
        @NotNull Instant start,
        @NotNull Instant finish) {
    }
}
