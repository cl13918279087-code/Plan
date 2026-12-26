package com.bank.cutplan.adapter.web.schedule;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.adapter.web.ws.PlanEvent;
import com.bank.cutplan.adapter.web.ws.PlanEventBus;
import com.bank.cutplan.application.schedule.BaselineDiffService;
import com.bank.cutplan.application.schedule.BaselineService;
import com.bank.cutplan.schedule.domain.model.BaselineDiff;
import com.bank.cutplan.schedule.domain.model.Baseline;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 基线接口（T-S4-06，设计 A-11）。
 *
 * <p>发布/撤销都会改变「全组共用的基准」，所以发布成功后广播 {@code BASELINE_PUBLISHED}：
 * 别人页面上的偏差列必须立刻跟着换基准，否则两个人看着同一份计划算出不同的偏差。
 */
@RestController
@RequestMapping("/api/v1/plans/{planId}/baselines")
public class BaselineController {

    private final BaselineService baselineService;
    private final BaselineDiffService diffService;
    private final PlanEventBus eventBus;

    public BaselineController(BaselineService baselineService, BaselineDiffService diffService,
                              PlanEventBus eventBus) {
        this.baselineService = baselineService;
        this.diffService = diffService;
        this.eventBus = eventBus;
    }

    /** 发布基线（自动撤销上一条生效基线）。 */
    @PostMapping
    public ApiResponse<BaselineService.BaselinePublished> publish(
        @PathVariable long planId,
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @RequestBody(required = false) PublishRequest req) {
        String reason = req == null ? null : req.reason();
        BaselineService.BaselinePublished published =
            baselineService.publish(planId, parseUser(userId), reason);

        eventBus.publish(planId, PlanEvent.BASELINE_PUBLISHED, PlanEvent.payload(
            "baselineId", published.baselineId(),
            "baselineNo", published.baselineNo(),
            "taskCount", published.taskCount(),
            "operatorId", userId == null ? "" : userId));
        return ApiResponse.ok(published, TraceIdFilter.current());
    }

    /** 基线列表（不含快照正文）。 */
    @GetMapping
    public ApiResponse<List<BaselineService.BaselineSummary>> list(@PathVariable long planId) {
        return ApiResponse.ok(baselineService.list(planId), TraceIdFilter.current());
    }

    /** 撤销基线。 */
    @PostMapping("/{baselineId}/revoke")
    public ApiResponse<Object> revoke(@PathVariable long planId,
                                      @PathVariable long baselineId,
                                      @RequestHeader(value = "X-User-Id", required = false) String userId,
                                      @Valid @RequestBody RevokeRequest req) {
        baselineService.revoke(planId, baselineId, parseUser(userId), req.reason());
        return ApiResponse.ok(null, TraceIdFilter.current());
    }

    /** 快照原文（对比页用）。 */
    @GetMapping("/{baselineId}/snapshot")
    public ApiResponse<SnapshotResponse> snapshot(@PathVariable long planId,
                                                 @PathVariable long baselineId) {
        Baseline baseline = baselineService.snapshot(planId, baselineId);
        return ApiResponse.ok(new SnapshotResponse(baseline.id(), baseline.baselineNo(),
            baseline.taskCount(), baseline.status(), baseline.snapshot()), TraceIdFilter.current());
    }

    /**
     * 基线对比（需求 V2.0 · 4.18.1~4.18.2）。
     *
     * <p>不传 baselineId 用当前生效基线；传了（含已撤销的历史基线）就比那一条。
     * 没有基线时由服务抛 E30222，不能在这里兜成一份空结果。
     */
    @GetMapping("/diff")
    public ApiResponse<BaselineDiff> diff(@PathVariable long planId,
                                         @RequestParam(required = false) Long baselineId) {
        return ApiResponse.ok(diffService.compare(planId, baselineId), TraceIdFilter.current());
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

    /** 发布请求：理由可空（自动撤销旧基线时用默认文案）。 */
    public record PublishRequest(@Size(max = 500) String reason) {
    }

    /** 撤销请求：理由必填（审计要求）。 */
    public record RevokeRequest(@NotBlank @Size(max = 500) String reason) {
    }

    /** 快照响应。 */
    public record SnapshotResponse(Long baselineId, int baselineNo, int taskCount, String status,
                                   String snapshot) {
    }
}
