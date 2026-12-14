package com.bank.cutplan.adapter.web.schedule;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.schedule.ApplyResult;
import com.bank.cutplan.application.schedule.PreviewResult;
import com.bank.cutplan.application.schedule.RescheduleService;
import com.bank.cutplan.application.schedule.UndoPreview;
import com.bank.cutplan.application.schedule.UndoResult;
import com.bank.cutplan.application.schedule.UndoService;
import com.bank.cutplan.schedule.domain.model.ScheduleMetrics;
import com.bank.cutplan.schedule.domain.model.SchedulePreview;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 排程与撤销接口的 HTTP 契约测试（T-S2-09 ~ T-S2-11）。
 *
 * <p>控制器此前没有测试，代价是报文结构写错了要等前端联调才发现。
 * 这里锁住四件事：路径与方法、请求体形状、错误码到 HTTP 状态码的映射、
 * 以及「操作人从 X-User-Id 取」这一约定。
 */
class ScheduleControllerTest {

    private RescheduleService rescheduleService;
    private UndoService undoService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        rescheduleService = mock(RescheduleService.class);
        undoService = mock(UndoService.class);
        // standaloneSetup 的默认消息转换器不注册 JavaTimeModule，
        // Instant 字段会解析失败（报 500），必须显式给一个带时间模块的转换器
        MappingJackson2HttpMessageConverter converter = new MappingJackson2HttpMessageConverter(
            JsonMapper.builder().addModule(new JavaTimeModule()).build());
        mockMvc = MockMvcBuilders
            .standaloneSetup(new ScheduleController(rescheduleService, undoService,
                new com.bank.cutplan.adapter.web.ws.PlanEventBus()))
            .setMessageConverters(converter)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("A-10 预览：报文正确，种子与成因传给应用层")
    void previewAcceptsSeeds() throws Exception {
        when(rescheduleService.preview(eq(1L), anyList(), eq(ChangeCause.MANUAL), eq(9L)))
            .thenReturn(samplePreview());

        mockMvc.perform(post("/api/v1/plans/1/reschedule/preview")
                .header("X-User-Id", "9")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"seeds\":[{\"taskPk\":88245,\"planStart\":\"2026-12-12T23:15:00Z\","
                    + "\"planFinish\":\"2026-12-12T23:45:00Z\"}],\"cause\":\"MANUAL\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(jsonPath("$.data.previewToken").value("pv_7f3a91c2"))
            .andExpect(jsonPath("$.data.expiresInSeconds").value(300));

        verify(rescheduleService).preview(eq(1L), anyList(), eq(ChangeCause.MANUAL), eq(9L));
    }

    @Test
    @DisplayName("A-10 预览：seeds 为空直接 400，不进业务层")
    void previewRejectsEmptySeeds() throws Exception {
        mockMvc.perform(post("/api/v1/plans/1/reschedule/preview")
                .header("X-User-Id", "9")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"seeds\":[]}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
    }

    @Test
    @DisplayName("A-11 应用：令牌与冲突确认参数透传")
    void applyPassesToken() throws Exception {
        when(rescheduleService.apply(eq(1L), eq("pv_7f3a91c2"), anyBoolean(), eq(9L)))
            .thenReturn(new ApplyResult(31L, "MANUAL：2 个任务、4 项变更", 2, 4));

        mockMvc.perform(post("/api/v1/plans/1/reschedule/apply")
                .header("X-User-Id", "9")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"previewToken\":\"pv_7f3a91c2\",\"acceptConflicts\":true,"
                    + "\"remark\":\"调整DB切换耗时\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.changeSetId").value(31));

        verify(rescheduleService).apply(eq(1L), eq("pv_7f3a91c2"), eq(true), eq(9L));
    }

    @Test
    @DisplayName("A-11 应用：预览过期按 410 返回，响应体带错误码")
    void applyReportsExpiredPreview() throws Exception {
        when(rescheduleService.apply(eq(1L), eq("pv_x"), anyBoolean(), eq(9L)))
            .thenThrow(new BusinessException(ErrorCode.E30410));

        mockMvc.perform(post("/api/v1/plans/1/reschedule/apply")
                .header("X-User-Id", "9")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"previewToken\":\"pv_x\"}"))
            .andExpect(status().isGone())
            .andExpect(jsonPath("$.code").value("E30410"));
    }

    @Test
    @DisplayName("A-12 撤销预览：GET 返回将要回退的内容")
    void undoPreviewIsReadOnly() throws Exception {
        when(undoService.preview(eq(1L), any())).thenReturn(sampleUndoPreview());

        mockMvc.perform(get("/api/v1/plans/1/undo/preview").header("X-User-Id", "9"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.changeSetId").value(31))
            .andExpect(jsonPath("$.data.interveningCount").value(2));
    }

    @Test
    @DisplayName("A-12b 回退：必须带 confirmed，缺失时按 409 拒绝")
    void undoRequiresConfirmation() throws Exception {
        when(undoService.undo(eq(1L), eq("pv_x"), eq(31L), eq(false), eq(9L)))
            .thenThrow(new BusinessException(ErrorCode.E30411));

        mockMvc.perform(post("/api/v1/plans/1/undo")
                .header("X-User-Id", "9")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"previewToken\":\"pv_x\",\"changeSetId\":31}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("E30411"));
    }

    @Test
    @DisplayName("A-12b 回退：确认后正常返回回退结果")
    void undoSucceeds() throws Exception {
        when(undoService.undo(eq(1L), eq("pv_x"), eq(31L), eq(true), eq(9L)))
            .thenReturn(new UndoResult(32L, 31L, 1, 2));

        mockMvc.perform(post("/api/v1/plans/1/undo")
                .header("X-User-Id", "9")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"previewToken\":\"pv_x\",\"changeSetId\":31,\"confirmed\":true}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.undoChangeSetId").value(32));
    }

    private static PreviewResult samplePreview() {
        SchedulePreview preview = new SchedulePreview(1L, ChangeCause.MANUAL,
            List.of(), List.of(), List.of(), java.util.Map.of(88245L, 7),
            java.time.Instant.parse("2026-12-12T15:00:00Z"));
        return new PreviewResult("pv_7f3a91c2", 300,
            new PreviewResult.PreviewSummary(0, 0, 0), preview.items(),
            preview.conflicts(), preview.warnings(),
            new ScheduleMetrics(1, 0, 2, 1, 12));
    }

    private static UndoPreview sampleUndoPreview() {
        return new UndoPreview(31L, "pv_x", 180, 9L,
            java.time.Instant.parse("2026-12-12T15:00:00Z"), ChangeCause.MANUAL,
            "MANUAL：1 个任务、2 项变更", List.of(), 1, 2);
    }
}
