package com.bank.cutplan.adapter.web.io;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.application.io.ExportService;
import com.bank.cutplan.io.domain.model.ExportJob;
import com.bank.cutplan.io.domain.model.ExportStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 导出接口（T-S4-03，设计 A-15 / A-16）。
 *
 * <p>发起是异步的：接口只建任务并立刻返回 jobId，
 * 真正渲染在后台做——10 万行 Excel 要几十秒，放在请求里做网关会超时。
 */
@RestController
@RequestMapping("/api/v1")
public class ExportController {

    private final ExportService exportService;

    public ExportController(ExportService exportService) {
        this.exportService = exportService;
    }

    /** A-15：发起导出。 */
    @PostMapping("/plans/{planId}/exports")
    public ApiResponse<ExportResponse> start(
        @PathVariable long planId,
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @RequestBody(required = false) StartRequest request) {
        Long templateId = request == null ? null : request.templateId();
        ExportJob job = exportService.start(planId, templateId, parseUser(userId));
        return ApiResponse.ok(new ExportResponse(job.id(), job.status(), null, null, null),
            TraceIdFilter.current());
    }

    /** A-16：查询导出进度。 */
    @GetMapping("/exports/{jobId}")
    public ApiResponse<ExportResponse> status(
        @PathVariable long jobId,
        @RequestHeader(value = "X-User-Id", required = false) String userId) {
        ExportJob job = exportService.statusFor(jobId, parseUser(userId));
        String url = job.status() == ExportStatus.SUCCEEDED ? exportService.downloadUrl(jobId) : null;
        return ApiResponse.ok(new ExportResponse(job.id(), job.status(), job.totalRows(),
            job.errorMessage(), url), TraceIdFilter.current());
    }

    /**
     * 下载导出文件（T-S5-05）。
     *
     * <p>走应用代理而不是把对象存储地址给前端：物理地址会泄露服务器目录，
     * 也绕过鉴权——拿到 URL 的人不需要任何身份就能下整份计划。
     * 这里按「发起人本人或计划成员」校验后再吐字节。
     */
    @GetMapping("/exports/{jobId}/download")
    public ResponseEntity<byte[]> download(
        @PathVariable long jobId,
        @RequestHeader(value = "X-User-Id", required = false) String userId) {
        byte[] content = exportService.downloadContent(jobId, parseUser(userId));
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"export-" + jobId + ".xlsx\"")
            .contentType(MediaType.parseMediaType(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
            .contentLength(content.length)
            .body(content);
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

    /** 发起导出的请求体（可为空）。 */
    public record StartRequest(Long templateId) {
    }

    /**
     * 导出进度响应。
     *
     * @param jobId        任务 id
     * @param status       状态
     * @param totalRows    导出行数
     * @param errorMessage 失败原因
     * @param downloadUrl  下载地址；未完成时为 null
     */
    public record ExportResponse(Long jobId, ExportStatus status, Integer totalRows,
                                 String errorMessage, String downloadUrl) {
    }
}
