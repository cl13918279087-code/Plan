package com.bank.cutplan.adapter.web.io;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.application.io.ExportService;
import com.bank.cutplan.io.domain.model.ExportJob;
import com.bank.cutplan.io.domain.model.ExportStatus;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 导出接口契约（T-S4-03，A-15 / A-16）。
 *
 * <p>盯住两件事：发起是异步的（只回 jobId 与 PENDING），
 * 以及未完成时不能给下载地址（给了就是让用户去下一个还不存在的文件）。
 */
class ExportControllerTest {

    private ExportService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(ExportService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new ExportController(service))
            .setControllerAdvice(new com.bank.cutplan.adapter.web.common.GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("发起导出：立刻返回 jobId 与待渲染状态")
    void startReturnsJobId() throws Exception {
        when(service.start(eq(1024L), eq(7L), anyLong()))
            .thenReturn(job(66L, ExportStatus.PENDING, null, null, null));

        mockMvc.perform(post("/api/v1/plans/1024/exports")
                .header("X-User-Id", "1001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"templateId\":7}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.jobId").value(66))
            .andExpect(jsonPath("$.data.status").value("PENDING"))
            .andExpect(jsonPath("$.data.downloadUrl").doesNotExist());
    }

    @Test
    @DisplayName("查询进度：已完成时给出下载地址")
    void statusReturnsDownloadUrl() throws Exception {
        when(service.statusFor(66L, 1001L))
            .thenReturn(job(66L, ExportStatus.SUCCEEDED, 120, null, null));
        when(service.downloadUrl(66L)).thenReturn("https://files/a.xlsx");

        mockMvc.perform(get("/api/v1/exports/66").header("X-User-Id", "1001"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("SUCCEEDED"))
            .andExpect(jsonPath("$.data.totalRows").value(120))
            .andExpect(jsonPath("$.data.downloadUrl").value("https://files/a.xlsx"));
    }

    @Test
    @DisplayName("任务不存在返回 404")
    void unknownJobReturnsNotFound() throws Exception {
        when(service.statusFor(999L, 1001L))
            .thenThrow(new BusinessException(ErrorCode.E30609, "999"));

        mockMvc.perform(get("/api/v1/exports/999").header("X-User-Id", "1001"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("E30609"));
    }

    @Test
    @DisplayName("下载：校验通过则吐字节并带附件头")
    void downloadStreamsFile() throws Exception {
        when(service.downloadContent(66L, 1001L)).thenReturn("xlsx".getBytes());

        mockMvc.perform(get("/api/v1/exports/66/download").header("X-User-Id", "1001"))
            .andExpect(status().isOk())
            .andExpect(header().string("Content-Disposition",
                "attachment; filename=\"export-66.xlsx\""))
            .andExpect(content().bytes("xlsx".getBytes()));
    }

    @Test
    @DisplayName("下载：非成员被拒（403）")
    void downloadDeniedForStranger() throws Exception {
        when(service.downloadContent(66L, 2002L))
            .thenThrow(new BusinessException(ErrorCode.E10003, "查看"));

        mockMvc.perform(get("/api/v1/exports/66/download").header("X-User-Id", "2002"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("E10003"));
    }

    @Test
    @DisplayName("查进度：非成员被拒（403），不再是裸 jobId 就能查")
    void statusDeniedForStranger() throws Exception {
        when(service.statusFor(66L, 2002L))
            .thenThrow(new BusinessException(ErrorCode.E10003, "查看"));

        mockMvc.perform(get("/api/v1/exports/66").header("X-User-Id", "2002"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("E10003"));
    }

    private static ExportJob job(long id, ExportStatus status, Integer rows, String error,
                                  String url) {
        ExportJob.Request request = new ExportJob.Request(1024L, 7L);
        ExportJob.State state = new ExportJob.State(status, url, rows, error, Instant.now());
        ExportJob.Created created = new ExportJob.Created(Instant.now(), 1001L);
        return ExportJob.restore(id, request, state, created);
    }
}
