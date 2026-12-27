package com.bank.cutplan.adapter.web.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.plan.TemplatePlanCreationService;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 切片 S-20b3b2b3c：模板实例化端点的入参翻译与错误分支。
 *
 * <p>只钉那些「编译能过但运行时静默出错」的点：窗口 ISO 串翻成 {@link TimeRange}
 * 的时区/端点是否正确、身份头非法时是否退 0（不能瞎认成 1 号去替别人建计划）、
 * 缺窗口是否被 Bean Validation 拦成 400 而非拿 null 去 Plan.create 里炸。
 */
class PlanTemplateControllerTest {

    private static final String BODY_OK = """
        {"newPlanCode":"P-NEW-01","newPlanName":"新计划","batchNo":"B2027-01",
         "start":"2027-03-01T22:00:00Z","finish":"2027-03-02T06:00:00Z"}
        """;

    private static MockMvc mvc(TemplatePlanCreationService service) {
        MappingJackson2HttpMessageConverter converter = new MappingJackson2HttpMessageConverter(
            JsonMapper.builder().addModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build());
        return MockMvcBuilders
            .standaloneSetup(new PlanTemplateController(service))
            .setMessageConverters(converter)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("正常：模板 key 与窗口按 ISO 时刻透传，返回体三段主键齐全")
    void instantiatePassesKeyAndWindow() throws Exception {
        TemplatePlanCreationService service = mock(TemplatePlanCreationService.class);
        when(service.instantiate(anyString(), anyString(), anyString(), anyString(), any(),
            anyLong())).thenReturn(new TemplatePlanCreationService.CreationResult(
                501L, 77L, "TPL-CUTOVER", 3, 12));

        mvc(service).perform(post("/api/v1/plan-templates/TPL-CUTOVER/instantiate")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-User-Id", "1001")
                .content(BODY_OK.getBytes(StandardCharsets.UTF_8)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(jsonPath("$.data.planPk").value(501))
            .andExpect(jsonPath("$.data.calendarId").value(77))
            .andExpect(jsonPath("$.data.templateVersion").value(3))
            .andExpect(jsonPath("$.data.taskCount").value(12));

        ArgumentCaptor<TimeRange> window = ArgumentCaptor.forClass(TimeRange.class);
        verify(service).instantiate(eq("TPL-CUTOVER"), eq("P-NEW-01"), eq("新计划"),
            eq("B2027-01"), window.capture(), eq(1001L));
        // 窗口端点必须原样落成 UTC 时刻：错一小时的表现是「新计划整体提前进割接窗口」
        assertThat(window.getValue().start()).isEqualTo(Instant.parse("2027-03-01T22:00:00Z"));
        assertThat(window.getValue().finish()).isEqualTo(Instant.parse("2027-03-02T06:00:00Z"));
    }

    @Test
    @DisplayName("身份头非数字：退 0 而不是 1，也不能让请求失败")
    void nonNumericUserFallsBackToZero() throws Exception {
        TemplatePlanCreationService service = mock(TemplatePlanCreationService.class);
        when(service.instantiate(anyString(), anyString(), anyString(), anyString(), any(),
            anyLong())).thenReturn(new TemplatePlanCreationService.CreationResult(
                501L, 77L, "TPL-CUTOVER", 1, 2));

        mvc(service).perform(post("/api/v1/plan-templates/TPL-CUTOVER/instantiate")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-User-Id", " abc ")
                .content(BODY_OK.getBytes(StandardCharsets.UTF_8)))
            .andExpect(status().isOk());
        verify(service).instantiate(anyString(), anyString(), anyString(), anyString(), any(),
            eq(0L));
    }

    @Test
    @DisplayName("缺 start：400 且不触服务（不能让 null 流进 Plan.create 变成 500）")
    void missingStartRejected() throws Exception {
        TemplatePlanCreationService service = mock(TemplatePlanCreationService.class);
        String body = """
            {"newPlanCode":"P-NEW-01","newPlanName":"新计划","batchNo":"B2027-01",
             "finish":"2027-03-02T06:00:00Z"}
            """;

        mvc(service).perform(post("/api/v1/plan-templates/TPL-CUTOVER/instantiate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.getBytes(StandardCharsets.UTF_8)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"))
            .andExpect(jsonPath("$.data").doesNotExist());
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("窗口反了：E30226 由 TimeRange 抛出，不透传成服务里的窗口校验")
    void reversedWindowRejectedBeforeService() throws Exception {
        TemplatePlanCreationService service = mock(TemplatePlanCreationService.class);
        String body = """
            {"newPlanCode":"P-NEW-01","newPlanName":"新计划","batchNo":"B2027-01",
             "start":"2027-03-02T06:00:00Z","finish":"2027-03-01T22:00:00Z"}
            """;

        mvc(service).perform(post("/api/v1/plan-templates/TPL-CUTOVER/instantiate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.getBytes(StandardCharsets.UTF_8)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E30226"));
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("模板不存在：E30509 原样透出 400，不被兜成通用失败")
    void templateMissingPropagates() throws Exception {
        TemplatePlanCreationService service = mock(TemplatePlanCreationService.class);
        when(service.instantiate(anyString(), anyString(), anyString(), anyString(), any(),
            anyLong())).thenThrow(new BusinessException(ErrorCode.E30509, "模板不存在或已删除：X"));

        mvc(service).perform(post("/api/v1/plan-templates/X/instantiate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(BODY_OK.getBytes(StandardCharsets.UTF_8)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E30509"));
    }

    @Test
    @DisplayName("编号撞号：409 E20005 透出，前端才能提示「换个编号」")
    void duplicatePlanCodeIs409() throws Exception {
        TemplatePlanCreationService service = mock(TemplatePlanCreationService.class);
        when(service.instantiate(anyString(), anyString(), anyString(), anyString(), any(),
            anyLong())).thenThrow(new BusinessException(ErrorCode.E20005, "P-NEW-01"));

        mvc(service).perform(post("/api/v1/plan-templates/TPL-CUTOVER/instantiate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(BODY_OK.getBytes(StandardCharsets.UTF_8)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("E20005"));
    }
}