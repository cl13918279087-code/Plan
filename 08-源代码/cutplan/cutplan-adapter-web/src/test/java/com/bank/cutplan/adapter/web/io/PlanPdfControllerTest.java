package com.bank.cutplan.adapter.web.io;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.io.PlanPdfExportService;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 4.21.3 PDF 导出接口契约：同步吐 PDF 字节、文件名带时间戳、失败走统一错误体。 */
class PlanPdfControllerTest {

    private PlanPdfExportService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(PlanPdfExportService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new PlanPdfController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    void returnsPdfBytesWithAttachmentFileName() throws Exception {
        byte[] pdf = "%PDF-1.4 fake".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        when(service.export(1024L)).thenReturn(pdf);

        mockMvc.perform(get("/api/v1/plans/1024/export/pdf"))
            .andExpect(status().isOk())
            .andExpect(content().contentType(MediaType.APPLICATION_PDF))
            .andExpect(header().string("Content-Disposition",
                org.hamcrest.Matchers.matchesPattern(
                    "attachment; filename=\"gantt-1024-\\d{8}-\\d{6}\\.pdf\"")))
            .andExpect(content().bytes(pdf));
    }

    @Test
    void planNotFoundGoesThroughGlobalHandler() throws Exception {
        when(service.export(999L)).thenThrow(new BusinessException(ErrorCode.E20002));

        mockMvc.perform(get("/api/v1/plans/999/export/pdf"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("E20002"));
    }
}
