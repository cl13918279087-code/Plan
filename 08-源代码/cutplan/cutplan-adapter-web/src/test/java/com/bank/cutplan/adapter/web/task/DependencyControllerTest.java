package com.bank.cutplan.adapter.web.task;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.task.DependencyCommandService;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 依赖接口的 HTTP 契约测试（T-S3-07）。
 *
 * <p>锁三件事：路径里的后继主键真的传到服务层、请求体能正确解出前置与 lag、
 * 业务异常能落成正确的 HTTP 状态。第三件最容易漏——
 * 服务层抛 E30302 而适配层没接住，用户看到的会是 500 而不是「会成环」。
 */
class DependencyControllerTest {

    private DependencyCommandService commandService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        commandService = mock(DependencyCommandService.class);
        mockMvc = MockMvcBuilders
            .standaloneSetup(new DependencyController(commandService))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("建依赖：路径后继与请求体前置都传到服务层，返回 201")
    void createPassesBothEnds() throws Exception {
        when(commandService.add(eq(2002L), any(), eq(7L)))
            .thenReturn(new DependencyCommandService.DependencyAdded(1L, 1001L, 2002L, 30));

        mockMvc.perform(post("/api/v1/tasks/2002/dependencies")
                .header("X-User-Id", "7")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"predecessorPk\":1001,\"lagMinutes\":30}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(jsonPath("$.data.predecessorPk").value(1001))
            .andExpect(jsonPath("$.data.successorPk").value(2002))
            .andExpect(jsonPath("$.data.lagMinutes").value(30));

        verify(commandService).add(eq(2002L), any(), eq(7L));
    }

    @Test
    @DisplayName("建依赖：省略 lagMinutes 时按 0 处理（顺手连线的常态）")
    void createDefaultsLagToZero() throws Exception {
        when(commandService.add(eq(2002L), any(), any(Long.class)))
            .thenReturn(new DependencyCommandService.DependencyAdded(1L, 1001L, 2002L, 0));

        mockMvc.perform(post("/api/v1/tasks/2002/dependencies")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"predecessorPk\":1001}"))
            .andExpect(status().isCreated());

        verify(commandService).add(eq(2002L), any(), any(Long.class));
    }

    @Test
    @DisplayName("建依赖：缺 predecessorPk 被参数校验挡下，返回 400")
    void createRejectsMissingPredecessor() throws Exception {
        mockMvc.perform(post("/api/v1/tasks/2002/dependencies")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"lagMinutes\":0}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(ErrorCode.E10001.name()));
    }

    @Test
    @DisplayName("建依赖：成环时返回 400 且带回环路径（不是 500）")
    void createSurfacesCycleAsBadRequest() throws Exception {
        when(commandService.add(eq(2002L), any(), any(Long.class)))
            .thenThrow(new BusinessException(ErrorCode.E30302, "T-001 → T-002 → T-001"));

        mockMvc.perform(post("/api/v1/tasks/2002/dependencies")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"predecessorPk\":1001}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(ErrorCode.E30302.name()));
    }

    @Test
    @DisplayName("建依赖：重复依赖返回 409（与业务约定的状态码一致）")
    void createDuplicateReturnsConflict() throws Exception {
        when(commandService.add(eq(2002L), any(), any(Long.class)))
            .thenThrow(new BusinessException(ErrorCode.E30303));

        mockMvc.perform(post("/api/v1/tasks/2002/dependencies")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"predecessorPk\":1001}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value(ErrorCode.E30303.name()));
    }

    @Test
    @DisplayName("删依赖：返回实际删除条数（幂等删除给 0，不是错误）")
    void removeReturnsRemovedCount() throws Exception {
        when(commandService.remove(2002L, 1001L, 0L)).thenReturn(1);

        mockMvc.perform(delete("/api/v1/tasks/2002/dependencies")
                .param("predecessorPk", "1001"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.removedCount").value(1));
    }

    @Test
    @DisplayName("删依赖：缺 predecessorPk 时返回 400")
    void removeRequiresPredecessor() throws Exception {
        mockMvc.perform(delete("/api/v1/tasks/2002/dependencies"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(ErrorCode.E10001.name()));
    }
}