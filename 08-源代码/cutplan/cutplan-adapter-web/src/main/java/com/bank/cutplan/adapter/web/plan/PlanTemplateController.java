package com.bank.cutplan.adapter.web.plan;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.application.plan.PlanTemplateService;
import com.bank.cutplan.application.plan.TemplatePlanCreationService;
import com.bank.cutplan.task.domain.model.TimeRange;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 计划模板接口（需求 V2.0 · 4.22，切片 S-20b3b2b3c）。
 *
 * <p>端点四个：
 * <ul>
 *   <li>{@code GET /api/v1/plan-templates}：模板列表（每个 key 取最新未删版本，S-20c1）；</li>
 *   <li>{@code POST /api/v1/plan-templates}：把指定计划当前结构存为模板（追加新版本，S-79）；</li>
 *   <li>{@code GET /api/v1/plan-templates/{templateKey}/versions}：该模板全部未删版本，S-79；</li>
 *   <li>{@code POST /api/v1/plan-templates/{templateKey}/instantiate}：套用模板最新未删版本建计划。</li>
 *   <li>{@code DELETE /api/v1/plan-templates/{templateKey}/versions/{version}：软删该版本（G-95-1，S-106）。</li>
 * </ul>
 * 前端建计划向导见 S-20c2。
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
    private final PlanTemplateService templateService;

    public PlanTemplateController(TemplatePlanCreationService creationService,
                                  PlanTemplateService templateService) {
        this.creationService = creationService;
        this.templateService = templateService;
    }

    /**
     * 模板列表（S-20c1）：每个 templateKey 的最新未删版本，含解析出的任务数与依赖数。
     *
     * <p>不分页：模板数量是「人手维护的几套割接套路」，不是业务数据；加 limit/offset
     * 只会让前端向导多一层空页（模板 0 个与不在第一页是两个完全不同的空态）。
     */
    @GetMapping
    public ApiResponse<List<PlanTemplateService.TemplateSummary>> list() {
        return ApiResponse.ok(templateService.listLatest(), TraceIdFilter.current());
    }

    /**
     * 把指定计划的当前结构存为模板（S-79，G-52-1 方案 A）。
     *
     * <p>语义是<b>追加新版本</b>：版本号由服务端取库内 max+1，请求体不接受 version；
     * 并发撞版报 {@code E30509}，不静默覆盖。模板标识非法/名称为空由领域层拦成 {@code E30509}。
     */
    @PostMapping
    public ApiResponse<PlanTemplateService.SavedVersion> save(
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @Valid @RequestBody SaveTemplateRequest req) {
        PlanTemplateService.SavedVersion saved = templateService.saveFromPlan(
            req.planId(), req.templateKey(), req.templateName(), req.remark(), parseUser(userId));
        return ApiResponse.ok(saved, TraceIdFilter.current());
    }

    /** 某模板的全部未删版本（新→旧），供向导选版（S-79）。 */
    @GetMapping("/{templateKey}/versions")
    public ApiResponse<List<PlanTemplateService.TemplateSummary>> versions(
        @PathVariable String templateKey) {
        return ApiResponse.ok(templateService.listVersions(templateKey), TraceIdFilter.current());
    }

    /**
     * 软删某模板的指定版本（G-95-1，S-106）：坏版本落库即永久存留、前端无入口，只能改库。
     *
     * <p>只置 {@code deleted_at}，不动物理行与骨架；身份门槛同实例化（仅要求已认证，
     * {@code X-User-Id} 缺失退 0 → 服务层报 {@code E10002} → 401）。
     */
    @DeleteMapping("/{templateKey}/versions/{version}")
    public ApiResponse<Integer> deleteVersion(
        @PathVariable String templateKey,
        @PathVariable int version,
        @RequestHeader(value = "X-User-Id", required = false) String userId) {
        return ApiResponse.ok(
            templateService.deleteVersion(templateKey, version, parseUser(userId)),
            TraceIdFilter.current());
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

    /** 存为模板请求（S-79）：源计划主键 + 模板标识/名称/备注；版本号不由调用方给。 */
    public record SaveTemplateRequest(
        @NotNull Long planId,
        @NotBlank @Size(max = 64) String templateKey,
        @NotBlank @Size(max = 200) String templateName,
        @Size(max = 1000) String remark) {
    }

    /** 套用模板建计划请求：新计划编号/名称/批次与新投产窗口。 */
    public record InstantiateRequest(
        @NotBlank @Size(max = 32) String newPlanCode,
        @NotBlank @Size(max = 200) String newPlanName,
        // 上限 32 与 plan.batch_no varchar(32) 对齐（S-90）：原先写 64，33~64 字的批次
        // 能通过校验、落到库才被拒成 500。领域 changeBatch 同上限兜底（非 Web 入口也拦）。
        @NotBlank @Size(max = 32) String batchNo,
        @NotNull Instant start,
        @NotNull Instant finish) {
    }
}
