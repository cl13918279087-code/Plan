package com.bank.cutplan.adapter.web.task;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.task.TaskPathService;
import com.bank.cutplan.schedule.domain.model.TaskPath;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 切片 S-10b：路径端点路径变量与 JSON 契约冒烟。
 *
 * <p>与 TaskInspectionControllerTest 同因：{@code @PathVariable} 取不到参数名时运行时 500，
 * 编译与单测都看不出来；这里锁「两个路径变量都传对 + 七个字段名对」。
 */
class TaskPathControllerTest {

    @Test
    @DisplayName("GET /plans/{planId}/tasks/{taskPk}/path：路径变量传对，链路字段名对")
    void pathEndpointPassesBothPathVariablesAndExposesChain() throws Exception {
        TaskPathService service = mock(TaskPathService.class);
        when(service.path(7L, 42L)).thenReturn(new TaskPath(
            42L, List.of(10L, 11L), List.of(50L), List.of(10L, 11L, 42L, 50L),
            List.of(11L, 42L), true, 0L));
        MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new TaskPathController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mockMvc.perform(get("/api/v1/plans/7/tasks/42/path"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(jsonPath("$.data.taskPk").value(42))
            .andExpect(jsonPath("$.data.ancestors[0]").value(10))
            .andExpect(jsonPath("$.data.ancestors[1]").value(11))
            .andExpect(jsonPath("$.data.descendants[0]").value(50))
            .andExpect(jsonPath("$.data.chain.length()").value(4))
            .andExpect(jsonPath("$.data.drivingPath[0]").value(11))
            .andExpect(jsonPath("$.data.drivingPath[1]").value(42))
            .andExpect(jsonPath("$.data.critical").value(true))
            .andExpect(jsonPath("$.data.totalFloatMinutes").value(0));
    }

    @Test
    @DisplayName("未排期任务：totalFloatMinutes 为 null 且按 JSON null 透出，不变成 0")
    void unscheduledTaskExposesNullFloat() throws Exception {
        TaskPathService service = mock(TaskPathService.class);
        when(service.path(8L, 43L)).thenReturn(new TaskPath(
            43L, List.of(), List.of(), List.of(43L), List.of(), false, null));
        MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new TaskPathController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mockMvc.perform(get("/api/v1/plans/8/tasks/43/path"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.critical").value(false))
            .andExpect(jsonPath("$.data.totalFloatMinutes").doesNotExist())
            .andExpect(jsonPath("$.data.drivingPath.length()").value(0));
    }

    @Test
    @DisplayName("任务不属于该计划：E30222 透出为业务错误码，不得伪装成成功空链路")
    void crossPlanTaskReportsBusinessError() throws Exception {
        TaskPathService service = mock(TaskPathService.class);
        when(service.path(9L, 44L)).thenThrow(new BusinessException(ErrorCode.E30222));
        MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new TaskPathController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mockMvc.perform(get("/api/v1/plans/9/tasks/44/path"))
            .andExpect(jsonPath("$.code").value("E30222"))
            .andExpect(jsonPath("$.data").doesNotExist());
    }
}
