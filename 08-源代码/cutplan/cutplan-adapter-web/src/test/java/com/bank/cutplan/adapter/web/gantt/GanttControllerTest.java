package com.bank.cutplan.adapter.web.gantt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.gantt.GanttQueryService;
import com.bank.cutplan.application.gantt.GanttWindow;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 甘特视窗接口的 HTTP 契约测试（T-S3-06，A-14）。
 *
 * <p>存在的理由和 {@code TaskControllerTest} 一样：路径变量与查询参数的对错，
 * 编译期与单元测试都发现不了——只有真打一次 HTTP 才验得出来。
 *
 * <p>这里特别盯住三件事：
 * <ul>
 *   <li>{@code planId} 路径变量能传到服务层（父 pom 早先没开 {@code -parameters}，
 *       那次缺陷让**所有带路径变量的请求在运行时全挂**）；</li>
 *   <li>{@code viewStart/viewEnd} 的 ISO-8601 串能正确解析成 {@code Instant}
 *       （带 Z 的 UTC 与带偏移的本地时间都要能收）；</li>
 *   <li>{@code size} 超过上限必须被拒（否则前端传个 size=100000 就能把库拖垮）。</li>
 * </ul>
 */
class GanttControllerTest {

    private GanttQueryService ganttQueryService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        ganttQueryService = mock(GanttQueryService.class);
        mockMvc = MockMvcBuilders
            .standaloneSetup(new GanttController(ganttQueryService))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    private static GanttWindow emptyWindow() {
        return new GanttWindow(1L, List.of(), List.of(), 0, 1, 500);
    }

    @Test
    @DisplayName("路径变量与时间参数都能正确传到服务层")
    void 参数绑定正确() throws Exception {
        when(ganttQueryService.load(any(), any(), any(), eq(1), eq(500)))
            .thenReturn(emptyWindow());

        mockMvc.perform(get("/api/v1/plans/7/gantt")
                .param("viewStart", "2026-12-20T00:00:00Z")
                .param("viewEnd", "2026-12-21T00:00:00Z"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"));

        ArgumentCaptor<Instant> start = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> end = ArgumentCaptor.forClass(Instant.class);
        verify(ganttQueryService).load(eq(7L), start.capture(), end.capture(), eq(1), eq(500));
        assertThat(start.getValue()).isEqualTo(Instant.parse("2026-12-20T00:00:00Z"));
        assertThat(end.getValue()).isEqualTo(Instant.parse("2026-12-21T00:00:00Z"));
    }

    @Test
    @DisplayName("带偏移量的本地时间也能解析（前端按计划时区拼串时就是这个形态）")
    void 带偏移时间可解析() throws Exception {
        when(ganttQueryService.load(any(), any(), any(), eq(1), eq(500)))
            .thenReturn(emptyWindow());

        mockMvc.perform(get("/api/v1/plans/7/gantt")
                .param("viewStart", "2026-12-20T08:00:00+08:00")
                .param("viewEnd", "2026-12-21T08:00:00+08:00"))
            .andExpect(status().isOk());

        ArgumentCaptor<Instant> start = ArgumentCaptor.forClass(Instant.class);
        verify(ganttQueryService).load(eq(7L), start.capture(), any(), eq(1), eq(500));
        assertThat(start.getValue()).isEqualTo(Instant.parse("2026-12-20T00:00:00Z"));
    }

    @Test
    @DisplayName("缺时间参数：400 + E10001，不进业务层")
    void 缺参数被拒() throws Exception {
        mockMvc.perform(get("/api/v1/plans/7/gantt"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));

        verify(ganttQueryService, org.mockito.Mockito.never())
            .load(any(), any(), any(), any(Integer.class), any(Integer.class));
    }

    @Test
    @DisplayName("size 超过 1000：被参数校验拦下")
    void 超大分页被拒() throws Exception {
        mockMvc.perform(get("/api/v1/plans/7/gantt")
                .param("viewStart", "2026-12-20T00:00:00Z")
                .param("viewEnd", "2026-12-21T00:00:00Z")
                .param("size", "100000"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
    }

    @Test
    @DisplayName("业务异常按错误码映射状态码（E20002 计划不存在 → 404）")
    void 业务异常映射状态码() throws Exception {
        when(ganttQueryService.load(any(), any(), any(), eq(1), eq(500)))
            .thenThrow(new BusinessException(ErrorCode.E20002));

        mockMvc.perform(get("/api/v1/plans/7/gantt")
                .param("viewStart", "2026-12-20T00:00:00Z")
                .param("viewEnd", "2026-12-21T00:00:00Z"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("E20002"));
    }
}
