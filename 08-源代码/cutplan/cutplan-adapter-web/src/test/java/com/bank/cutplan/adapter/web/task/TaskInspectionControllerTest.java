package com.bank.cutplan.adapter.web.task;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.task.TaskInspectionService;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 切片 S-08b：检查器端点路径变量与响应结构冒烟。
 *
 * <p>与 TaskControllerTest 同因：{@code @PathVariable} 在不带参数名时靠 -parameters，
 * 取不到就在运行时 500，编译与单测都看不出来。这里只锁「两个路径变量都传对 + 字段名对」。
 */
class TaskInspectionControllerTest {

    @Test
    @DisplayName("GET /plans/{planId}/tasks/{taskPk}/inspection：两个路径变量都传到服务层")
    void inspectionEndpointPassesBothPathVariables() throws Exception {
        TaskInspectionService service = mock(TaskInspectionService.class);
        when(service.inspectView(7L, 42L)).thenReturn(new TaskInspectionService.InspectionView(
            42L, Instant.parse("2027-01-04T02:00:00Z"), Instant.parse("2027-01-04T03:00:00Z"),
            true, "PREDECESSOR", 120,
            List.of(new TaskInspectionService.FactorView("DRIVEN_PREDECESSOR", 10L,
                Instant.parse("2027-01-04T02:00:00Z"), 120, 0, "前置 10 驱动"))));
        MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new TaskInspectionController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mockMvc.perform(get("/api/v1/plans/7/tasks/42/inspection"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(jsonPath("$.data.taskPk").value(42))
            .andExpect(jsonPath("$.data.scheduled").value(true))
            .andExpect(jsonPath("$.data.dominantSource").value("PREDECESSOR"))
            .andExpect(jsonPath("$.data.factors[0].kind").value("DRIVEN_PREDECESSOR"))
            .andExpect(jsonPath("$.data.factors[0].gainMinutes").value(120));
    }
}
