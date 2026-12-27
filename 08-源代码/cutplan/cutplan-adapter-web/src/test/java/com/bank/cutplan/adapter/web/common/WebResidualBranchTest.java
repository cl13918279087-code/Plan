package com.bank.cutplan.adapter.web.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.formula.FormulaColumnController;
import com.bank.cutplan.adapter.web.io.ExportController;
import com.bank.cutplan.adapter.web.io.ImportController;
import com.bank.cutplan.adapter.web.schedule.BaselineController;
import com.bank.cutplan.adapter.web.task.DependencyController;
import com.bank.cutplan.adapter.web.task.TaskController;
import com.bank.cutplan.adapter.web.ws.PlanEvent;
import com.bank.cutplan.adapter.web.ws.PlanEventBus;
import com.bank.cutplan.application.formula.FormulaColumnSaveResult;
import com.bank.cutplan.application.formula.FormulaColumnService;
import com.bank.cutplan.application.io.ExportService;
import com.bank.cutplan.application.io.ImportService;
import com.bank.cutplan.application.schedule.BaselineService;
import com.bank.cutplan.application.task.DependencyCommandService;
import com.bank.cutplan.application.task.TaskCommandService;
import com.bank.cutplan.application.task.TaskPageQueryService;
import com.bank.cutplan.application.task.TaskQueryService;
import com.bank.cutplan.application.task.TaskStructureService;
import com.bank.cutplan.io.domain.model.ImportStrategy;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.multipart.MultipartFile;

/**
 * Web 层残余静默分支（切片 56）。
 *
 * <p>盯的全是「出错了也不报错、只是默默换了个人/换了个数」的分支：
 * 操作人请求头解析失败、上传文件读不出来、事件载荷把 null 归一。
 */
class WebResidualBranchTest {

    private static MockMvc mvc(Object controller) {
        return MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("任务：非法 X-User-Id 不得当成某个人，操作人一律退回 null，事件里留空串")
    void taskOperatorHeaderFallsBackToNull() throws Exception {
        TaskCommandService commandService = mock(TaskCommandService.class);
        TaskQueryService queryService = mock(TaskQueryService.class);
        TaskStructureService structureService = mock(TaskStructureService.class);
        PlanEventBus bus = new PlanEventBus();
        when(commandService.create(any(), any())).thenReturn(
            new TaskCommandService.TaskCreated(9L, "T-9", "1", 1));
        when(commandService.update(any(), any(), any())).thenReturn(
            new TaskCommandService.TaskUpdated(9L, "1", 2, 1024L));
        when(structureService.move(any(), any(), any())).thenReturn(
            new TaskStructureService.TaskMoved(9L, "1.1", 3));
        when(queryService.planIdOf(9L)).thenReturn(1024L);
        MockMvc mvc = mvc(new TaskController(commandService, queryService, structureService, bus,
            mock(TaskPageQueryService.class)));

        mvc.perform(post("/api/v1/plans/1024/tasks")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"新任务\"}"))
            .andExpect(status().isCreated());
        mvc.perform(patch("/api/v1/tasks/9")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":1,\"name\":\"改名\"}"))
            .andExpect(status().isOk());
        mvc.perform(delete("/api/v1/tasks/9"))
            .andExpect(status().isOk());
        mvc.perform(post("/api/v1/tasks/9/move")
                .header("X-User-Id", "abc")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"newSortNo\":1,\"expectedVersion\":1}"))
            .andExpect(status().isOk());

        verify(commandService).create(any(), isNull());
        verify(commandService).update(any(), any(), isNull());
        verify(structureService).move(any(), any(), isNull());

        List<PlanEvent> events = bus.resume(1024L, 0L).replay();
        assertThat(events).hasSize(4);
        // 没带头的三个请求：事件里操作人留空串，不能写成 null 让前端显示 "null"
        assertThat(events.subList(0, 3))
            .allSatisfy(e -> assertThat(e.payload().get("operatorId")).isEqualTo(""));
        // 带头但非数字：事件沿用原始串（与库内审计的 null 不一致，已登记 L-83）
        assertThat(events.get(3).payload().get("operatorId")).isEqualTo("abc");
        // 新建没给 parentPk：事件载荷必须写 0（顶级），不能写成 null 让前端丢掉整棵子树
        assertThat(((Number) events.get(0).payload().get("parentPk")).longValue()).isZero();
    }

    @Test
    @DisplayName("导入：上传文件读不出来时带原文件名报错，不吞成通用失败")
    void importUploadReportsFileNameWhenReadFails() throws IOException {
        ImportService service = mock(ImportService.class);
        MultipartFile file = mock(MultipartFile.class);
        when(file.getOriginalFilename()).thenReturn("批量任务.xlsx");
        when(file.getBytes()).thenThrow(new IOException("磁盘读失败"));

        ImportController controller = new ImportController(service);
        assertThatThrownBy(() -> controller.upload(1024L, file, ImportStrategy.SKIP, null))
            .isInstanceOf(UncheckedIOException.class)
            .hasMessageContaining("批量任务.xlsx");
    }

    @Test
    @DisplayName("导入/导出/基线/依赖：身份头解析失败一律退回 0，不得默默当成 1 号用户")
    void identityHeaderFallbackIsSystemUser() throws Exception {
        ImportService importService = mock(ImportService.class);
        when(importService.apply(anyLong(), any(), anyLong(), any(Boolean.class)))
            .thenReturn(new com.bank.cutplan.application.io.ImportApplyResult(0, 0, 0, 0));
        mvc(new ImportController(importService))
            .perform(post("/api/v1/imports/7/apply")
                .header("X-User-Id", "abc")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"confirmed\":true}"))
            .andExpect(status().isOk());
        verify(importService).apply(eq(7L), isNull(), eq(0L), eq(true));

        ExportService exportService = mock(ExportService.class);
        when(exportService.downloadContent(eq(66L), anyLong())).thenReturn(new byte[] {1});
        MockMvc exportMvc = mvc(new ExportController(exportService));
        exportMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/v1/exports/66/download"))
            .andExpect(status().isOk());
        exportMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/v1/exports/66/download").header("X-User-Id", "abc"))
            .andExpect(status().isOk());
        verify(exportService, org.mockito.Mockito.times(2)).downloadContent(66L, 0L);

        BaselineService baselineService = mock(BaselineService.class);
        PlanEventBus bus = new PlanEventBus();
        when(baselineService.publish(eq(1024L), anyLong(), any())).thenReturn(
            new BaselineService.BaselinePublished(11L, 1, 20, null));
        mvc(new BaselineController(baselineService,
            mock(com.bank.cutplan.application.schedule.BaselineDiffService.class), bus))
            .perform(post("/api/v1/plans/1024/baselines"))
            .andExpect(status().isOk());
        verify(baselineService).publish(1024L, 0L, null);
        assertThat(bus.resume(1024L, 0L).replay().get(0).payload().get("operatorId"))
            .isEqualTo("");

        DependencyCommandService dependencyService = mock(DependencyCommandService.class);
        when(dependencyService.remove(anyLong(), anyLong(), anyLong())).thenReturn(1);
        mvc(new DependencyController(dependencyService))
            .perform(delete("/api/v1/tasks/9/dependencies").param("predecessorPk", "8")
                .header("X-User-Id", "abc"))
            .andExpect(status().isOk());
        verify(dependencyService).remove(9L, 8L, 0L);
    }

    @Test
    @DisplayName("公式列：身份头非法退回 0；请求体没带 columns 视为清空而不是抛错")
    void formulaColumnsNormalizeMissingBody() throws Exception {
        FormulaColumnService columnService = mock(FormulaColumnService.class);
        when(columnService.save(anyLong(), any(), anyLong()))
            .thenReturn(new FormulaColumnSaveResult(List.of(), null));
        MockMvc mvc = mvc(new FormulaColumnController(columnService,
            mock(com.bank.cutplan.application.formula.FormulaEvaluationService.class),
            mock(com.bank.cutplan.application.formula.FormulaAggregateService.class)));

        mvc.perform(put("/api/v1/plans/1024/formula-columns")
                .header("X-User-Id", "abc")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isOk());

        verify(columnService).save(eq(1024L), eq(List.of()), eq(0L));
    }

    @Test
    @DisplayName("事件：payload 传 null 归一为不可变空表，序列化不得 NPE")
    void planEventNormalizesNullPayload() {
        PlanEvent event = new PlanEvent("RESYNC", 1L, 2L, null, "2026-12-23T00:00:00Z");
        assertThat(event.payload()).isEmpty();
        assertThat(event.payload()).isUnmodifiable();
    }

    @Test
    @DisplayName("总线：从未产生过事件的计划，订阅数为 0（不能抛空指针给运维）")
    void subscriberCountUnknownPlanIsZero() {
        assertThat(new PlanEventBus().subscriberCount(999L)).isZero();
    }
}
