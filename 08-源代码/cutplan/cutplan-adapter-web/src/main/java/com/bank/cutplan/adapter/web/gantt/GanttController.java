package com.bank.cutplan.adapter.web.gantt;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.application.gantt.GanttQueryService;
import com.bank.cutplan.application.gantt.GanttWindow;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 甘特视窗数据接口（A-14）。
 *
 * <p>甘特不一次性全量加载：视窗时间范围 + 分页，横向滚动时按新视窗重新取数。
 * 5000 任务全字段约 3MB JSON，一次性拉完首屏 2 秒的指标就破了。
 */
@RestController
@RequestMapping("/api/v1/plans/{planId}")
public class GanttController {

    private final GanttQueryService ganttQueryService;

    public GanttController(GanttQueryService ganttQueryService) {
        this.ganttQueryService = ganttQueryService;
    }

    /**
     * 取视窗内的任务与依赖。
     *
     * @param viewStart 视窗左边界
     * @param viewEnd   视窗右边界
     * @param page      页码，从 1 开始
     * @param size      每页条数
     */
    @GetMapping("/gantt")
    public ApiResponse<GanttWindow> gantt(
        @PathVariable Long planId,
        @RequestParam @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
        Instant viewStart,
        @RequestParam @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
        Instant viewEnd,
        @RequestParam(defaultValue = "1") @Min(1) int page,
        @RequestParam(defaultValue = "500") @Min(1) @Max(1000) int size) {
        GanttWindow window = ganttQueryService.load(planId, viewStart, viewEnd, page, size);
        return ApiResponse.ok(window, TraceIdFilter.current());
    }
}
