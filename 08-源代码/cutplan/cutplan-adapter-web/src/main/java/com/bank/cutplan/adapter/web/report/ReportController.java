package com.bank.cutplan.adapter.web.report;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.application.report.ReportService;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内置报告接口（需求 V2.0 · 4.21.1，切片 S-17b）。
 *
 * <p>四张报告共用一个只读端点：路径里的 {@code kind} 取 {@code overdue} / {@code weekly} /
 * {@code critical} / {@code deviation}（区分大小写，与前端 api/report.ts 的常量一一对应）。
 * 未知 kind 直接回 400（E10001），不回落成某一张报告——回错报告比报错更难查。
 *
 * <p>{@code baselineId} 只对 {@code deviation} 有意义（不传用当前生效基线），
 * 其余三张与基线无关、忽略该参数。服务返回的 record 直接作 JSON 契约，不再二次转手。
 */
@RestController
@RequestMapping("/api/v1")
public class ReportController {

    private final ReportService reportService;

    public ReportController(ReportService reportService) {
        this.reportService = reportService;
    }

    /** 四张内置报告：数字与明细同一响应（4.21.1）。 */
    @GetMapping("/plans/{planId}/reports/{kind}")
    public ApiResponse<Object> report(@PathVariable long planId,
                                      @PathVariable String kind,
                                      @RequestParam(required = false) Long baselineId) {
        Object data = switch (kind) {
            case "overdue" -> reportService.overdue(planId);
            case "weekly" -> reportService.weekly(planId);
            case "critical" -> reportService.critical(planId);
            case "deviation" -> reportService.deviation(planId, baselineId);
            default -> throw new BusinessException(ErrorCode.E10001, "未知报告类型：" + kind);
        };
        return ApiResponse.ok(data, TraceIdFilter.current());
    }
}
