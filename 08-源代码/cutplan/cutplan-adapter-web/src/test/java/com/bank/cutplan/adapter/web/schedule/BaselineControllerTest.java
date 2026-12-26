package com.bank.cutplan.adapter.web.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.ws.PlanEventBus;
import com.bank.cutplan.application.schedule.BaselineDiffService;
import com.bank.cutplan.application.schedule.BaselineService;
import com.bank.cutplan.schedule.domain.model.BaselineDiff;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 基线接口契约（T-S4-06）。
 *
 * <p>盯住三件事：发布返回的字段形状对得上、撤销必须带理由（400）、发布后广播事件
 * （别人页面上的偏差列要跟着换基准）。
 */
class BaselineControllerTest {

    private BaselineService service;
    private BaselineDiffService diffService;
    private PlanEventBus eventBus;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = org.mockito.Mockito.mock(BaselineService.class);
        diffService = org.mockito.Mockito.mock(BaselineDiffService.class);
        eventBus = new PlanEventBus();
        mockMvc = MockMvcBuilders.standaloneSetup(
            new BaselineController(service, diffService, eventBus)).build();
    }

    @Test
    @DisplayName("发布基线返回 baselineNo 与 taskCount")
    void publishReturnsBaselineInfo() throws Exception {
        when(service.publish(eq(1024L), eq(1001L), any()))
            .thenReturn(new BaselineService.BaselinePublished(77L, 3, 42, 2));

        mockMvc.perform(post("/api/v1/plans/1024/baselines")
                .header("X-User-Id", "1001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"需求冻结\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.baselineId").value(77))
            .andExpect(jsonPath("$.data.baselineNo").value(3))
            .andExpect(jsonPath("$.data.taskCount").value(42))
            .andExpect(jsonPath("$.data.revokedBaselineNo").value(2));
    }

    @Test
    @DisplayName("发布后广播 BASELINE_PUBLISHED：基准变了，别人页面上的偏差要跟着变")
    void publishBroadcastsEvent() throws Exception {
        when(service.publish(anyLong(), anyLong(), any()))
            .thenReturn(new BaselineService.BaselinePublished(77L, 1, 5, null));

        mockMvc.perform(post("/api/v1/plans/1024/baselines")
                .header("X-User-Id", "1001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isOk());

        assertThat(eventBus.currentSeq(1024L)).isEqualTo(1L);
    }

    @Test
    @DisplayName("撤销缺理由返回 400：撤销是管理动作，必须留痕")
    void revokeWithoutReasonRejected() throws Exception {
        mockMvc.perform(post("/api/v1/plans/1024/baselines/77/revoke")
                .header("X-User-Id", "1001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("列表返回基线摘要")
    void listReturnsSummaries() throws Exception {
        when(service.list(1024L)).thenReturn(List.of(new BaselineService.BaselineSummary(
            77L, 3, 42, "ACTIVE", 1001L, Instant.parse("2026-12-14T02:00:00Z"),
            null, null, null)));

        mockMvc.perform(get("/api/v1/plans/1024/baselines"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].baselineNo").value(3))
            .andExpect(jsonPath("$.data[0].status").value("ACTIVE"));
    }

    @Test
    @DisplayName("快照原文可取回")
    void snapshotReturnsContent() throws Exception {
        when(service.snapshot(eq(1024L), eq(77L)))
            .thenReturn(com.bank.cutplan.schedule.domain.model.Baseline.restore(77L,
                new com.bank.cutplan.schedule.domain.model.Baseline.Data(1024L, 3,
                    "{\"tasks\":[]}", 0, "ACTIVE", 1001L, Instant.parse("2026-12-14T02:00:00Z")),
                null));

        mockMvc.perform(get("/api/v1/plans/1024/baselines/77/snapshot"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.snapshot").value("{\"tasks\":[]}"));
    }

    @Test
    @DisplayName("基线对比：不传 baselineId 时以 null 交给服务取生效基线，汇总字段原样透出")
    void diffWithoutBaselineIdUsesActive() throws Exception {
        BaselineDiff diff = new BaselineDiff(12L, 2, List.of(),
            new BaselineDiff.Summary(3, 1, 1, 0, -10, 30, 2, 40, 10));
        when(diffService.compare(eq(1024L), eq(null))).thenReturn(diff);

        mockMvc.perform(get("/api/v1/plans/1024/baselines/diff"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.baselineId").value(12))
            .andExpect(jsonPath("$.data.summary.affectedCount").value(2))
            .andExpect(jsonPath("$.data.summary.projectFinishDeviationMinutes").value(30))
            .andExpect(jsonPath("$.data.summary.selfMinutes").value(10));
        verify(diffService).compare(1024L, null);
    }

    @Test
    @DisplayName("基线对比：传了 baselineId 就按主键比，不偷换成生效基线")
    void diffWithBaselineIdPassesItThrough() throws Exception {
        when(diffService.compare(eq(1024L), eq(11L)))
            .thenReturn(new BaselineDiff(11L, 1, List.of(),
                new BaselineDiff.Summary(1, 0, 0, 0, 0, 0, 0, 0, 0)));

        mockMvc.perform(get("/api/v1/plans/1024/baselines/diff").param("baselineId", "11"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.baselineNo").value(1));
        verify(diffService).compare(1024L, 11L);
    }

    @Test
    @DisplayName("撤销成功后调用服务并返回成功")
    void revokeDelegatesToService() throws Exception {
        mockMvc.perform(post("/api/v1/plans/1024/baselines/77/revoke")
                .header("X-User-Id", "1001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"需求变更\"}"))
            .andExpect(status().isOk());

        verify(service).revoke(eq(1024L), eq(77L), eq(1001L), eq("需求变更"));
    }

}
