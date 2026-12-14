package com.bank.cutplan.adapter.web.task;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.task.TaskCommandService;
import com.bank.cutplan.application.task.TaskQueryService;
import com.bank.cutplan.application.task.TaskStructureService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 任务接口的路径变量冒烟测试（T-S2-11 补）。
 *
 * <p>存在的理由：父 pom 早先没开编译器的 {@code -parameters} 开关，
 * 而 Spring MVC 的 {@code @PathVariable} 在不写参数名时靠反射取参数名，
 * 取不到就在运行时抛 IllegalArgumentException——**每个带路径变量的请求全挂**，
 * 但编译与单测都发现不了（此前控制器没有任何测试）。
 *
 * <p>这类缺陷只能靠真正打一次 HTTP 来发现，所以这里只锁一件事：
 * 路径变量能正确传到服务层。
 */
class TaskControllerTest {

    private TaskCommandService commandService;
    private TaskQueryService queryService;
    private TaskStructureService structureService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        commandService = mock(TaskCommandService.class);
        queryService = mock(TaskQueryService.class);
        structureService = mock(TaskStructureService.class);
        mockMvc = MockMvcBuilders
            .standaloneSetup(new TaskController(commandService, queryService, structureService,
                new com.bank.cutplan.adapter.web.ws.PlanEventBus()))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("A-01 树查询：路径变量 planId 传到服务层（-parameters 生效的护栏）")
    void treeQueryReceivesPlanId() throws Exception {
        when(queryService.children(eq(1L), any())).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/plans/1/tasks/tree"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"));

        verify(queryService).children(eq(1L), eq(null));
    }

    @Test
    @DisplayName("A-01 树查询：parentPk 作为查询参数透传")
    void treeQueryReceivesParentPk() throws Exception {
        when(queryService.children(eq(1L), any())).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/plans/1/tasks/tree").param("parentPk", "42"))
            .andExpect(status().isOk());

        verify(queryService).children(eq(1L), eq(42L));
    }
}
