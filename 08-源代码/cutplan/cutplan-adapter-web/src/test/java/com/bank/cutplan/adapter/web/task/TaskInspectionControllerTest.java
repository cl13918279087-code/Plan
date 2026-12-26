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

    @Test
    @DisplayName("日历顺延因素透出非工作日清单：JSON 为 yyyy-MM-dd 字符串数组，非日历因素为空数组")
    void calendarFactorExposesNonWorkingDatesAsIsoStrings() throws Exception {
        TaskInspectionService service = mock(TaskInspectionService.class);
        when(service.inspectView(8L, 43L)).thenReturn(new TaskInspectionService.InspectionView(
            43L, Instant.parse("2027-01-11T01:00:00Z"), Instant.parse("2027-01-11T02:00:00Z"),
            true, "CALENDAR", 3780,
            List.of(new TaskInspectionService.FactorView("CALENDAR_SHIFT", null,
                Instant.parse("2027-01-11T01:00:00Z"), 3780, 3780,
                List.of("2027-01-09", "2027-01-10"), "顺延"),
                new TaskInspectionService.FactorView("PROJECT_START", null,
                    Instant.parse("2027-01-08T10:00:00Z"), 0, 0, "项目起点"))));
        MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new TaskInspectionController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mockMvc.perform(get("/api/v1/plans/8/tasks/43/inspection"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.factors[0].nonWorkingDates[0]").value("2027-01-09"))
            .andExpect(jsonPath("$.data.factors[0].nonWorkingDates[1]").value("2027-01-10"))
            .andExpect(jsonPath("$.data.factors[0].nonWorkingDates.length()").value(2))
            .andExpect(jsonPath("$.data.factors[1].nonWorkingDates.length()").value(0));
    }

    @Test
    @DisplayName("操作人 JSON 契约：有人的因素透出 operatorId，其余为 null（不得变成 0）")
    void operatorIdIsExposedAndNullWhenUnknown() throws Exception {
        TaskInspectionService service = mock(TaskInspectionService.class);
        when(service.inspectView(9L, 44L)).thenReturn(new TaskInspectionService.InspectionView(
            44L, Instant.parse("2027-01-05T02:00:00Z"), Instant.parse("2027-01-05T03:00:00Z"),
            true, "MANUAL_CONSTRAINT", 540,
            List.of(new TaskInspectionService.FactorView("MANUAL_CONSTRAINT", null,
                Instant.parse("2027-01-05T02:00:00Z"), 540, 0, List.of(), "人工约束", 2001L),
                new TaskInspectionService.FactorView("PROJECT_START", null,
                    Instant.parse("2027-01-04T01:00:00Z"), 0, 0, "项目起点"))));
        MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new TaskInspectionController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mockMvc.perform(get("/api/v1/plans/9/tasks/44/inspection"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.factors[0].kind").value("MANUAL_CONSTRAINT"))
            .andExpect(jsonPath("$.data.factors[0].operatorId").value(2001))
            .andExpect(jsonPath("$.data.factors[1].operatorId").doesNotExist());
    }
}
