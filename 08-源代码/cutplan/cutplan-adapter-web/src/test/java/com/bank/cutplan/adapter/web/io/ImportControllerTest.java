package com.bank.cutplan.adapter.web.io;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.io.ImportApplyResult;
import com.bank.cutplan.application.io.ImportService;
import com.bank.cutplan.application.io.ImportUploadResult;
import com.bank.cutplan.io.domain.model.ImportDiff;
import com.bank.cutplan.io.domain.model.ImportRowError;
import com.bank.cutplan.io.domain.model.ImportStrategy;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 导入接口契约（T-S4-04 / T-S4-05，A-17 / A-18）。
 *
 * <p>断言只盯「响应长什么样」：差异计数、令牌、行错误明细、应用结果。
 * 业务规则在应用层与领域层测，接口层只保证这些字段不再丢。
 */
class ImportControllerTest {

    private ImportService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(ImportService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new ImportController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("上传并解析：返回差异计数、预览令牌与行错误")
    void uploadReturnsDiffSummary() throws Exception {
        ImportDiff diff = new ImportDiff(1024L, ImportStrategy.SKIP,
            List.of(new ImportDiff.DiffItem("000002", null, "新增任务",
                Map.of("name", "新增任务"), Map.of(), null)),
            List.of(), List.of(), List.of(),
            List.of(new ImportRowError(3, "duration_minutes", "不是数字：2.5 天")));
        ImportUploadResult result = new ImportUploadResult(7L, diff, "token-1", 1, 1);
        when(service.uploadAndParse(eq(1024L), any(), any(), any(), anyLong()))
            .thenReturn(result);

        MockMultipartFile file = new MockMultipartFile("file", "a.xlsx",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            new byte[] {1, 2, 3});

        mockMvc.perform(multipart("/api/v1/plans/1024/imports").file(file)
                .param("strategy", "SKIP"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.jobId").value(7))
            .andExpect(jsonPath("$.data.previewToken").value("token-1"))
            .andExpect(jsonPath("$.data.creates").value(1))
            .andExpect(jsonPath("$.data.updates").value(0))
            .andExpect(jsonPath("$.data.errorRows").value(1))
            .andExpect(jsonPath("$.data.errorCount").value(1))
            .andExpect(jsonPath("$.data.errors[0].row").value(3));
    }

    @Test
    @DisplayName("缺必填列返回 400")
    void missingColumnReturnsBadRequest() throws Exception {
        when(service.uploadAndParse(eq(1024L), any(), any(), any(), anyLong()))
            .thenThrow(new BusinessException(ErrorCode.E30601, "name"));

        MockMultipartFile file = new MockMultipartFile("file", "a.xlsx",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            new byte[] {1});

        mockMvc.perform(multipart("/api/v1/plans/1024/imports").file(file)
                .param("strategy", "SKIP"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E30601"));
    }

    @Test
    @DisplayName("应用导入：路径按 jobId 定位，返回四项计数")
    void applyUsesJobId() throws Exception {
        when(service.apply(eq(7L), eq("token-1"), anyLong(), anyBoolean()))
            .thenReturn(new ImportApplyResult(2, 1, 0, 3));

        mockMvc.perform(post("/api/v1/imports/7/apply")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-User-Id", "1001")
                .content("{\"previewToken\":\"token-1\",\"confirmed\":true}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.created").value(2))
            .andExpect(jsonPath("$.data.updated").value(1))
            .andExpect(jsonPath("$.data.deleted").value(3));
    }

    @Test
    @DisplayName("REPLACE 未二次确认返回 400")
    void applyWithoutConfirmationReturnsBadRequest() throws Exception {
        when(service.apply(eq(7L), any(), anyLong(), anyBoolean()))
            .thenThrow(new BusinessException(ErrorCode.E30611));

        mockMvc.perform(post("/api/v1/imports/7/apply")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-User-Id", "1001")
                .content("{\"confirmed\":false}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E30611"));
    }
}
