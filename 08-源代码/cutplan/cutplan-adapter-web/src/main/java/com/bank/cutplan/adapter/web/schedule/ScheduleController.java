package com.bank.cutplan.adapter.web.schedule;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.adapter.web.ws.PlanEvent;
import com.bank.cutplan.adapter.web.ws.PlanEventBus;
import com.bank.cutplan.application.schedule.ApplyResult;
import com.bank.cutplan.application.schedule.PreviewResult;
import com.bank.cutplan.application.schedule.RescheduleService;
import com.bank.cutplan.application.schedule.SeedChange;
import com.bank.cutplan.application.schedule.UndoPreview;
import com.bank.cutplan.application.schedule.UndoResult;
import com.bank.cutplan.application.schedule.UndoService;
import com.bank.cutplan.task.domain.model.ChangeCause;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 排程与撤销接口（T-S2-09 ~ T-S2-11：A-10 / A-11 / A-12 / A-12b）。
 *
 * <p>控制器只做三件事：接参数、转命令、包响应。任何业务判断都不写在这里——
 * 一旦控制器里出现 if，同一规则就会在别的入口再写一遍，然后两边慢慢不一致。
 *
 * <p>操作人取 {@code X-User-Id} 头：审计与变更集都要落人，没有操作人的操作一律拒绝。
 */
@RestController
@RequestMapping("/api/v1/plans/{planId}")
public class ScheduleController {

    private final RescheduleService rescheduleService;
    private final UndoService undoService;
    private final PlanEventBus eventBus;

    public ScheduleController(RescheduleService rescheduleService, UndoService undoService,
                              PlanEventBus eventBus) {
        this.rescheduleService = rescheduleService;
        this.undoService = undoService;
        this.eventBus = eventBus;
    }

    /**
     * A-10：重算预览。
     *
     * <p>只算不落库。返回令牌与影响面板（哪些任务会变成什么样），
     * 令牌 5 分钟有效，过期需重新预览。
     */
    @PostMapping("/reschedule/preview")
    public ApiResponse<PreviewResult> preview(
        @PathVariable Long planId,
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @Valid @RequestBody PreviewRequest req) {
        List<SeedChange> seeds = req.seeds().stream()
            .map(ScheduleController::toSeedChange)
            .toList();
        PreviewResult result = rescheduleService.preview(planId, seeds, req.cause(),
            parseUser(userId));
        return ApiResponse.ok(result, TraceIdFilter.current());
    }

    /**
     * A-11：应用重算。
     *
     * <p>逐任务比对版本后单事务写回；任一行版本漂移即整体回滚并返回 409。
     */
    @PostMapping("/reschedule/apply")
    public ApiResponse<ApplyResult> apply(
        @PathVariable Long planId,
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @Valid @RequestBody ApplyRequest req) {
        ApplyResult result = rescheduleService.apply(planId, req.previewToken(),
            req.acceptConflicts(), parseUser(userId));
        // 重算一次能改动上千行：让前端按 100ms 窗口聚合刷新（设计 §9.6 第 3 条），
        // 逐行发 TASK_UPDATED 会把一个批量操作炸成上千条消息
        eventBus.publish(planId, PlanEvent.TASKS_BULK_UPDATED, PlanEvent.payload(
            "affectedTaskCount", result.changedTaskCount(),
            "operatorId", userId == null ? "" : userId));
        return ApiResponse.ok(result, TraceIdFilter.current());
    }

    /**
     * A-12：撤销预览（只读）。
     *
     * <p>告诉用户将要回退的是谁的哪一步改动、之后还有多少次修订，
     * 以及一个 3 分钟有效的确认令牌。
     */
    @GetMapping("/undo/preview")
    public ApiResponse<UndoPreview> undoPreview(
        @PathVariable Long planId,
        @RequestHeader(value = "X-User-Id", required = false) String userId) {
        UndoPreview preview = undoService.preview(planId, parseUser(userId));
        return ApiResponse.ok(preview, TraceIdFilter.current());
    }

    /**
     * A-12b：执行回退一步。
     *
     * <p>必须带预览令牌与二次确认；回退生成新的变更记录，原记录保留。
     */
    @PostMapping("/undo")
    public ApiResponse<UndoResult> undo(
        @PathVariable Long planId,
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @Valid @RequestBody UndoRequest req) {
        UndoResult result = undoService.undo(planId, req.previewToken(), req.changeSetId(),
            req.confirmed(), parseUser(userId));
        return ApiResponse.ok(result, TraceIdFilter.current());
    }

    private static SeedChange toSeedChange(SeedRequest request) {
        if (request.planStart() != null && request.planFinish() != null) {
            return SeedChange.withTime(request.taskPk(), request.planStart(),
                request.planFinish());
        }
        if (request.durationMinutes() != null) {
            return SeedChange.withDuration(request.taskPk(), request.durationMinutes());
        }
        return SeedChange.ofTask(request.taskPk());
    }

    private static Long parseUser(String userId) {
        if (userId == null || userId.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(userId.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * A-10 请求体。
     *
     * <p>{@code seeds} 是变更种子：只给 {@code taskPk} 表示「该任务的改动已保存，
     * 只算级联」；带上时间或工期表示「改动尚未保存，先看结果」。
     */
    public record PreviewRequest(
        @NotEmpty(message = "seeds 不能为空") List<@Valid SeedRequest> seeds,
        ChangeCause cause
    ) {
    public PreviewRequest {
        seeds = seeds == null ? java.util.List.of() : java.util.List.copyOf(seeds);
    }
        /** 缺省成因按人工编辑处理。 */
        public ChangeCause cause() {
            return cause == null ? ChangeCause.MANUAL : cause;
        }
    }

    /** 变更种子。 */
    public record SeedRequest(
        @NotNull(message = "缺少 taskPk") Long taskPk,
        Instant planStart,
        Instant planFinish,
        Integer durationMinutes
    ) {
    }

    /** A-11 请求体。 */
    public record ApplyRequest(
        @NotNull(message = "缺少 previewToken") String previewToken,
        boolean acceptConflicts,
        String remark
    ) {
    }

    /** A-12b 请求体。 */
    public record UndoRequest(
        @NotNull(message = "缺少 previewToken") String previewToken,
        @NotNull(message = "缺少 changeSetId")
        @Positive(message = "changeSetId 必须为正") Long changeSetId,
        boolean confirmed
    ) {
    }
}
