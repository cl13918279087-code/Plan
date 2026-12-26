package com.bank.cutplan.adapter.web.report;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.report.ReportService;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 切片 S-17b：报告端点 kind 路由、baselineId 透传与错误分支。
 *
 * <p>路径变量取不到参数名、kind 写错回落成另一张报告，这两类都是运行时才炸/静默出错，
 * 编译与 ReportServiceTest 都看不见，所以这里逐条钉死。
 */
class ReportControllerTest {

    private static MockMvc mvc(ReportService service) {
        // standaloneSetup 默认转换器不带 JavaTimeModule，Instant 会退化成数值时间戳；
        // 生产用 Spring Boot 自动装配（ISO-8601），故显式给同一形态（同 ScheduleControllerTest）
        MappingJackson2HttpMessageConverter converter = new MappingJackson2HttpMessageConverter(
            JsonMapper.builder().addModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build());
        return MockMvcBuilders
            .standaloneSetup(new ReportController(service))
            .setMessageConverters(converter)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("overdue：planId 传对，count/totalDelayMinutes/rows 三个字段名对且明细同响应")
    void overdueRoutesToServiceWithPlanId() throws Exception {
        ReportService service = mock(ReportService.class);
        Instant finish = Instant.parse("2026-12-20T02:00:00Z");
        when(service.overdue(7L)).thenReturn(new ReportService.OverdueReport(
            1, 30L, List.of(new ReportService.OverdueRow(
                42L, "T-001", "1", "逾期任务", finish, 50, 30))));

        mvc(service).perform(get("/api/v1/plans/7/reports/overdue"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(jsonPath("$.data.count").value(1))
            .andExpect(jsonPath("$.data.totalDelayMinutes").value(30))
            .andExpect(jsonPath("$.data.rows[0].taskPk").value(42))
            .andExpect(jsonPath("$.data.rows[0].delayMinutes").value(30));
        verify(service).overdue(7L);
    }

    @Test
    @DisplayName("weekly：三张明细表各自透出，周界为 ISO 时刻字符串")
    void weeklyExposesThreeBuckets() throws Exception {
        ReportService service = mock(ReportService.class);
        Instant start = Instant.parse("2026-12-21T00:00:00Z");
        when(service.weekly(8L)).thenReturn(new ReportService.WeeklyReport(
            start, start.plusSeconds(7 * 86400L),
            List.of(new ReportService.WeeklyRow(1L, "T-1", "1", "本周开始", start, 20, false)),
            List.of(), List.of()));

        mvc(service).perform(get("/api/v1/plans/8/reports/weekly"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.weekStart").value("2026-12-21T00:00:00Z"))
            .andExpect(jsonPath("$.data.starts[0].taskPk").value(1))
            .andExpect(jsonPath("$.data.finishes.length()").value(0))
            .andExpect(jsonPath("$.data.milestones.length()").value(0));
        verify(service).weekly(8L);
    }

    @Test
    @DisplayName("critical：时差为空按 JSON null 透出，不变成 0")
    void criticalExposesNullFloatAsNull() throws Exception {
        ReportService service = mock(ReportService.class);
        when(service.critical(9L)).thenReturn(new ReportService.CriticalReport(
            1, List.of(new ReportService.CriticalRow(
                5L, "T-5", "2.1", "关键任务", null, null, null))));

        mvc(service).perform(get("/api/v1/plans/9/reports/critical"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.count").value(1))
            .andExpect(jsonPath("$.data.rows[0].totalFloatMinutes").doesNotExist());
        verify(service).critical(9L);
    }

    @Test
    @DisplayName("deviation：baselineId 原样透传；不传时为 null（走当前生效基线）")
    void deviationPassesOptionalBaselineId() throws Exception {
        ReportService service = mock(ReportService.class);
        when(service.deviation(eq(10L), eq(77L))).thenReturn(new ReportService.DeviationReport(
            77L, 3, null, List.of(), List.of(1L)));
        when(service.deviation(eq(10L), isNull())).thenReturn(new ReportService.DeviationReport(
            78L, 4, null, List.of(), List.of()));

        MockMvc mvc = mvc(service);
        mvc.perform(get("/api/v1/plans/10/reports/deviation").param("baselineId", "77"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.baselineId").value(77))
            .andExpect(jsonPath("$.data.baselineNo").value(3))
            .andExpect(jsonPath("$.data.affectedTaskPks[0]").value(1));
        mvc.perform(get("/api/v1/plans/10/reports/deviation"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.baselineNo").value(4));
        verify(service).deviation(10L, 77L);
        verify(service).deviation(10L, null);
    }

    @Test
    @DisplayName("未知 kind 与大小写不符：400 E10001，不回落成任何一张报告")
    void unknownKindIsRejectedWithoutCallingService() throws Exception {
        ReportService service = mock(ReportService.class);
        MockMvc mvc = mvc(service);

        mvc.perform(get("/api/v1/plans/7/reports/summary"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        mvc.perform(get("/api/v1/plans/7/reports/OVERDUE"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("偏差看板无基线：E30222 原样透出，不兜成零偏差空报告")
    void deviationWithoutBaselinePropagatesError() throws Exception {
        ReportService service = mock(ReportService.class);
        when(service.deviation(11L, null)).thenThrow(new BusinessException(ErrorCode.E30222));

        mvc(service).perform(get("/api/v1/plans/11/reports/deviation"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("E30222"));
    }
}
