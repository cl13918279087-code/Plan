package com.bank.cutplan.adapter.web.io;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.io.ImportService;
import com.bank.cutplan.io.domain.model.ImportParseResult;
import com.bank.cutplan.io.domain.model.ImportRow;
import com.bank.cutplan.io.domain.model.ImportRowError;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 导入接口契约（T-S4-04）。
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
    @DisplayName("上传并解析：返回总行数与行错误")
    void uploadReturnsParseSummary() throws Exception {
        ImportParseResult result = new ImportParseResult(Map.of(0, "task_id", 1, "name"),
            List.of(new ImportRow(3, "000001", Map.of("task_id", "000001"), "不是数字：2.5 天")),
            List.of(new ImportRowError(3, "duration_minutes", "不是数字")), false);
        when(service.uploadAndParse(eq(1024L), any(), any(), any(), anyLong()))
            .thenReturn(result);

        MockMultipartFile file = new MockMultipartFile("file", "a.xlsx",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            new byte[] {1, 2, 3});

        mockMvc.perform(multipart("/api/v1/plans/1024/imports").file(file)
                .param("strategy", "SKIP"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.totalRows").value(1))
            .andExpect(jsonPath("$.data.errorRows").value(1))
            .andExpect(jsonPath("$.data.errors[0].row").value(3))
            .andExpect(jsonPath("$.data.errors[0].message").value("不是数字"));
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
}
