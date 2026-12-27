package com.bank.cutplan.adapter.web.io;

import com.bank.cutplan.application.io.PlanPdfExportService;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 甘特图 PDF 导出接口（需求 4.21.3）。
 *
 * <p>同步返回字节：只导出一份计划的甘特视图，不是 Excel 那种十万行全字段重活。
 * 失败语义与其它接口一致（业务异常走全局处理器回 JSON + 错误码），前端按错误码分派提示。
 */
@RestController
@RequestMapping("/api/v1")
public class PlanPdfController {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final PlanPdfExportService service;

    public PlanPdfController(PlanPdfExportService service) {
        this.service = service;
    }

    /** 4.21.3：导出甘特图 PDF。 */
    @GetMapping("/plans/{planId}/export/pdf")
    public ResponseEntity<byte[]> export(@PathVariable long planId) {
        byte[] content = service.export(planId);
        String fileName = "gantt-" + planId + "-" + ZonedDateTime.now(ZONE).format(STAMP) + ".pdf";
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"")
            .contentType(MediaType.APPLICATION_PDF)
            .contentLength(content.length)
            .body(content);
    }
}
