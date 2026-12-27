package com.bank.cutplan.adapter.web.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.formula.FormulaColumnController;
import com.bank.cutplan.adapter.web.io.ExportController;
import com.bank.cutplan.adapter.web.io.ImportController;
import com.bank.cutplan.adapter.web.schedule.BaselineController;
import com.bank.cutplan.adapter.web.task.DependencyController;
import com.bank.cutplan.adapter.web.task.TaskController;
import com.bank.cutplan.adapter.web.task.TaskLockController;
import com.bank.cutplan.adapter.web.ws.PlanEventBus;
import com.bank.cutplan.application.formula.FormulaColumnSaveResult;
import com.bank.cutplan.application.formula.FormulaColumnService;
import com.bank.cutplan.application.formula.FormulaEvaluationService;
import com.bank.cutplan.application.io.ExportService;
import com.bank.cutplan.application.io.ImportApplyResult;
import com.bank.cutplan.application.io.ImportService;
import com.bank.cutplan.application.schedule.BaselineService;
import com.bank.cutplan.application.task.DependencyCommandService;
import com.bank.cutplan.application.task.EditLockService;
import com.bank.cutplan.application.task.TaskCommandService;
import com.bank.cutplan.application.task.TaskPageQueryService;
import com.bank.cutplan.application.task.TaskQueryService;
import com.bank.cutplan.application.task.TaskStructureService;
import com.bank.cutplan.io.domain.model.ExportJob;
import com.bank.cutplan.io.domain.model.ExportStatus;
import com.bank.cutplan.task.domain.repository.EditLockHolder;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 入参脏值的降级契约（切片 45）。
 *
 * <p>控制器里那些 {@code null} / 空白 / 非数字的身份头、空请求体、逗号列表里的坏片段，
 * 走错一步都不会报错——它们要么把操作人悄悄降级成 0（写进审计就是「系统用户」），
 * 要么把「没二次确认」当成「已确认」直接覆盖计划。所以这里逐条钉死
 * **降级后的取值**，而不是只断言「没抛异常」。
 *
 * <p>同时锁住跨控制器的一致性：同一个脏身份头在九个控制器里必须得到同一个结果，
 * 一处漏了 {@code trim()}，就只有一个接口把操作人记成 0，事后按人追责查不出来。
 */
@DisplayName("Web 层 · 入参脏值降级")
class ParamDegradationContractTest {

    private static ExportJob exportJob(long id, ExportStatus status, Integer rows, String error) {
        return ExportJob.restore(id, new ExportJob.Request(1024L, null),
            new ExportJob.State(status, null, rows, error, Instant.EPOCH),
            new ExportJob.Created(Instant.EPOCH, 1001L));
    }

    private static MockMvc mvc(Object controller) {
        return MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("身份头带空格：仍认作本人（漏 trim 会把操作人降级成系统用户 0）")
    void paddedIdentityHeaderStillResolvesToUser() throws Exception {
        BaselineService service = mock(BaselineService.class);
        when(service.publish(eq(1024L), eq(1001L), isNull()))
            .thenReturn(new BaselineService.BaselinePublished(77L, 3, 42, null));

        mvc(new BaselineController(service,
            mock(com.bank.cutplan.application.schedule.BaselineDiffService.class),
            new PlanEventBus()))
            .perform(post("/api/v1/plans/1024/baselines")
                .header("X-User-Id", " 1001 ")
                .contentType(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk());

        verify(service).publish(eq(1024L), eq(1001L), isNull());
    }

    @Test
    @DisplayName("身份头不是数字：退回 0，不许 500（脏头不能把请求打成系统故障）")
    void nonNumericIdentityHeaderFallsBackToZero() throws Exception {
        BaselineService service = mock(BaselineService.class);
        when(service.publish(eq(1024L), eq(0L), isNull()))
            .thenReturn(new BaselineService.BaselinePublished(77L, 3, 42, null));

        mvc(new BaselineController(service,
            mock(com.bank.cutplan.application.schedule.BaselineDiffService.class),
            new PlanEventBus()))
            .perform(post("/api/v1/plans/1024/baselines")
                .header("X-User-Id", "u-1001")
                .contentType(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk());

        verify(service).publish(eq(1024L), eq(0L), isNull());
    }

    @Test
    @DisplayName("删依赖：身份头为负数时按 0 记，不把负 id 写进审计")
    void negativeIdentityHeaderIsClampedToZero() throws Exception {
        DependencyCommandService commandService = mock(DependencyCommandService.class);
        when(commandService.remove(eq(7L), eq(5L), eq(0L))).thenReturn(1);

        mvc(new DependencyController(commandService))
            .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/api/v1/tasks/7/dependencies")
                .param("predecessorPk", "5")
                .header("X-User-Id", "-1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.removedCount").value(1));

        verify(commandService).remove(eq(7L), eq(5L), eq(0L));
    }

    @Test
    @DisplayName("发起导出不带请求体：templateId 传 null（默认模板），不是 0")
    void exportWithoutBodyPassesNullTemplate() throws Exception {
        ExportService service = mock(ExportService.class);
        when(service.start(eq(1024L), isNull(), eq(1001L)))
            .thenReturn(exportJob(66L, ExportStatus.PENDING, null, null));

        mvc(new ExportController(service))
            .perform(post("/api/v1/plans/1024/exports").header("X-User-Id", "1001"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.jobId").value(66));

        verify(service).start(eq(1024L), isNull(), eq(1001L));
    }

    @Test
    @DisplayName("导出未成功：不给下载地址（给了就是让用户去下一个还不存在的文件）")
    void exportNotSucceededHasNoDownloadUrl() throws Exception {
        ExportService service = mock(ExportService.class);
        when(service.statusFor(eq(66L), eq(1001L)))
            .thenReturn(exportJob(66L, ExportStatus.FAILED, null, "渲染失败：模板缺列"));

        mvc(new ExportController(service))
            .perform(get("/api/v1/exports/66").header("X-User-Id", "1001"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.downloadUrl").doesNotExist())
            .andExpect(jsonPath("$.data.errorMessage").value("渲染失败：模板缺列"));

        verify(service, org.mockito.Mockito.never()).downloadUrl(66L);
    }

    @Test
    @DisplayName("应用导入不带请求体：按「未确认」传下去，绝不当成已确认")
    void importApplyWithoutBodyIsNotTreatedAsConfirmed() throws Exception {
        ImportService service = mock(ImportService.class);
        when(service.apply(eq(7L), isNull(), eq(1001L), eq(false)))
            .thenReturn(new ImportApplyResult(0, 0, 0, 0));

        mvc(new ImportController(service))
            .perform(post("/api/v1/imports/7/apply").header("X-User-Id", "1001"))
            .andExpect(status().isOk());

        verify(service).apply(eq(7L), isNull(), eq(1001L), eq(false));
    }

    @Test
    @DisplayName("批量锁状态：逗号列表里的空片段与坏主键被跳过，好主键照常返回")
    void batchLockSkipsBlankAndNonNumericTokens() throws Exception {
        EditLockService lockService = mock(EditLockService.class);
        when(lockService.holder(eq(7L))).thenReturn(Optional.of(
            new EditLockHolder(7L, "1001", "张三", Instant.parse("2026-12-14T00:01:00Z"))));

        mvc(new TaskLockController(lockService))
            .perform(get("/api/v1/tasks/locks").param("taskPks", "7, ,abc,").header("X-User-Id", "1001"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].taskPk").value(7));

        verify(lockService, org.mockito.Mockito.never()).holder(eq(0L));
    }

    @Test
    @DisplayName("批量锁状态：没有身份头时 mine 一律 false，不因 null 报空指针")
    void batchLockWithoutIdentityIsNeverMine() throws Exception {
        EditLockService lockService = mock(EditLockService.class);
        when(lockService.holder(eq(7L))).thenReturn(Optional.of(
            new EditLockHolder(7L, "1001", "张三", Instant.parse("2026-12-14T00:01:00Z"))));

        mvc(new TaskLockController(lockService))
            .perform(get("/api/v1/tasks/locks").param("taskPks", "7"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].mine").value(false));
    }

    @Test
    @DisplayName("任务列表：整棵树的扇平视图原样透出（甘特与导出都走这条）")
    void taskListIsExposed() throws Exception {
        TaskQueryService queryService = mock(TaskQueryService.class);
        when(queryService.list(eq(1024L)))
            .thenReturn(new TaskQueryService.TaskList(0, List.of()));

        mvc(new TaskController(mock(TaskCommandService.class), queryService,
            mock(TaskStructureService.class), new PlanEventBus(),
            mock(TaskPageQueryService.class)))
            .perform(get("/api/v1/plans/1024/tasks"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(0));
    }

    @Test
    @DisplayName("保存公式列：身份头只有空白时按 0 传下去，由应用层决定拒还是拒")
    void blankIdentityHeaderBecomesZeroForFormulaSave() throws Exception {
        FormulaColumnService columnService = mock(FormulaColumnService.class);
        when(columnService.save(eq(1024L), any(), eq(0L)))
            .thenReturn(new FormulaColumnSaveResult(List.of(), null));

        mvc(new FormulaColumnController(columnService, mock(FormulaEvaluationService.class),
            mock(com.bank.cutplan.application.formula.FormulaAggregateService.class)))
            .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put("/api/v1/plans/1024/formula-columns")
                .header("X-User-Id", "   ")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"columns\":[]}"))
            .andExpect(status().isOk());
    }

    @Test
    @DisplayName("审计来源：XFF 是主机名且 remoteAddr 为空时给 null，绝不把非 IP 写进 inet 列")
    void auditIpRejectsNonIpValues() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/plans/1/tasks");
        request.addHeader("X-Forwarded-For", "proxy.internal, 10.0.0.1");
        request.setRemoteAddr("");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            assertThat(new HttpAuditContext().operatorIp())
                .as("主机名会让 inet 列写入失败，必须降级成 null")
                .isNull();
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }
}
