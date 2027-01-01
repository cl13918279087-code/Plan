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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.plan.PlanTemplateService;
import com.bank.cutplan.application.plan.TemplatePlanCreationService;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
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
        return mvc(service, mock(PlanTemplateService.class));
    }

    private static MockMvc mvc(TemplatePlanCreationService service,
                               PlanTemplateService templateService) {
        MappingJackson2HttpMessageConverter converter = new MappingJackson2HttpMessageConverter(
            JsonMapper.builder().addModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build());
        return MockMvcBuilders
            .standaloneSetup(new PlanTemplateController(service, templateService))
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
    @DisplayName("匿名（无 X-User-Id）：操作人退 0 透传，服务层 E10002 成 401 向调用者透出（G-84-1）")
    void anonymousInstantiateRejectedWithE10002() throws Exception {
        TemplatePlanCreationService service = mock(TemplatePlanCreationService.class);
        when(service.instantiate(anyString(), anyString(), anyString(), anyString(), any(),
            eq(0L))).thenThrow(new BusinessException(ErrorCode.E10002));

        mvc(service).perform(post("/api/v1/plan-templates/TPL-CUTOVER/instantiate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(BODY_OK.getBytes(StandardCharsets.UTF_8)))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("E10002"));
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
    @DisplayName("批次 33 字：400 且不触服务（库列 varchar(32)，放进去就是 500）")
    void batchNoTooLongRejected() throws Exception {
        TemplatePlanCreationService service = mock(TemplatePlanCreationService.class);
        String json = "{\"newPlanCode\":\"P-NEW-01\",\"newPlanName\":\"新计划\",\"batchNo\":\""
            + "B".repeat(33) + "\",\"start\":\"2027-03-01T22:00:00Z\",\"finish\":\"2027-03-02T06:00:00Z\"}";
        mvc(service).perform(post("/api/v1/plan-templates/TPL-CUTOVER/instantiate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.getBytes(StandardCharsets.UTF_8)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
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

    @Test
    @DisplayName("模板列表：最新版本号/备注/任务数/依赖数原样透出，空列表也回 200")
    void listReturnsSummaries() throws Exception {
        TemplatePlanCreationService creation = mock(TemplatePlanCreationService.class);
        PlanTemplateService templateService = mock(PlanTemplateService.class);
        when(templateService.listLatest()).thenReturn(List.of(
            new PlanTemplateService.TemplateSummary("TPL-A", "割接模板", 2, "备注", 3, 1)));

        mvc(creation, templateService).perform(get("/api/v1/plan-templates"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].templateKey").value("TPL-A"))
            .andExpect(jsonPath("$.data[0].templateName").value("割接模板"))
            .andExpect(jsonPath("$.data[0].version").value(2))
            .andExpect(jsonPath("$.data[0].remark").value("备注"))
            .andExpect(jsonPath("$.data[0].taskCount").value(3))
            .andExpect(jsonPath("$.data[0].dependencyCount").value(1));
        verifyNoInteractions(creation);
    }

    @Test
    @DisplayName("模板列表：某行骨架损坏 E30509 透出 400 且点名模板与版本，不静默显示 0 个任务")
    void listCorruptTemplatePropagates() throws Exception {
        TemplatePlanCreationService creation = mock(TemplatePlanCreationService.class);
        PlanTemplateService templateService = mock(PlanTemplateService.class);
        when(templateService.listLatest()).thenThrow(new BusinessException(ErrorCode.E30509,
            "模板 TPL-B 第 1 版骨架损坏：模板骨架不是合法 JSON"));

        mvc(creation, templateService).perform(get("/api/v1/plan-templates"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E30509"))
            .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    @DisplayName("存为模板：planId/标识/名称/备注透传，版本号不由请求给；请求体多带 version 直接 400")
    void saveTemplatePassesFields() throws Exception {
        TemplatePlanCreationService creation = mock(TemplatePlanCreationService.class);
        PlanTemplateService templateService = mock(PlanTemplateService.class);
        when(templateService.saveFromPlan(anyLong(), anyString(), anyString(), anyString(),
            anyLong())).thenReturn(
                new PlanTemplateService.SavedVersion(88L, "TPL-A", "割接模板", 3));

        mvc(creation, templateService).perform(post("/api/v1/plan-templates")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-User-Id", "1001")
                .content(("{\"planId\":8192,\"templateKey\":\"TPL-A\",\"templateName\":\"割接模板\","
                    + "\"remark\":\"演练\"}").getBytes(StandardCharsets.UTF_8)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(88))
            .andExpect(jsonPath("$.data.templateKey").value("TPL-A"))
            .andExpect(jsonPath("$.data.version").value(3));

        verify(templateService).saveFromPlan(8192L, "TPL-A", "割接模板", "演练", 1001L);
        verifyNoInteractions(creation);
        // 请求体不能自定版本号：多带 version 字段被当未知字段拒 400（不允许覆盖已有版本的旁路）
        mvc(creation, templateService).perform(post("/api/v1/plan-templates")
                .contentType(MediaType.APPLICATION_JSON)
                .content(("{\"planId\":8192,\"templateKey\":\"TPL-A\",\"templateName\":\"割接模板\","
                    + "\"version\":1}").getBytes(StandardCharsets.UTF_8)))
            .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("存为模板：缺 planId 或标识为空白 → 400，不触服务（不能让 null 流进仓储查计划）")
    void saveTemplateValidatesBody() throws Exception {
        TemplatePlanCreationService creation = mock(TemplatePlanCreationService.class);
        PlanTemplateService templateService = mock(PlanTemplateService.class);

        mvc(creation, templateService).perform(post("/api/v1/plan-templates")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"templateKey\":\"TPL-A\",\"templateName\":\"割接模板\"}"
                    .getBytes(StandardCharsets.UTF_8)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        mvc(creation, templateService).perform(post("/api/v1/plan-templates")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"planId\":1,\"templateKey\":\" \",\"templateName\":\"割接模板\"}"
                    .getBytes(StandardCharsets.UTF_8)))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(templateService);
    }

    @Test
    @DisplayName("版本列表：新→旧透出，未知 key 的 E30509 透成 400 不变成空列表")
    void versionsList() throws Exception {
        TemplatePlanCreationService creation = mock(TemplatePlanCreationService.class);
        PlanTemplateService templateService = mock(PlanTemplateService.class);
        when(templateService.listVersions("TPL-A")).thenReturn(List.of(
            new PlanTemplateService.TemplateSummary("TPL-A", "割接模板", 2, "新", 3, 1),
            new PlanTemplateService.TemplateSummary("TPL-A", "割接模板", 1, null, 2, 0)));
        when(templateService.listVersions("TPL-X")).thenThrow(
            new BusinessException(ErrorCode.E30509, "模板不存在或已删除：TPL-X"));

        mvc(creation, templateService).perform(get("/api/v1/plan-templates/TPL-A/versions"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(2))
            .andExpect(jsonPath("$.data[0].version").value(2))
            .andExpect(jsonPath("$.data[1].version").value(1));
        mvc(creation, templateService).perform(get("/api/v1/plan-templates/TPL-X/versions"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E30509"));
    }

    @Test
    @DisplayName("软删版本：DELETE 带 X-User-Id 透传操作人并回影响行数，缺头退 0 由服务报 E10002 成 401")
    void deleteVersion() throws Exception {
        TemplatePlanCreationService creation = mock(TemplatePlanCreationService.class);
        PlanTemplateService templateService = mock(PlanTemplateService.class);
        when(templateService.deleteVersion("TPL-A", 2, 1001L)).thenReturn(1);
        when(templateService.deleteVersion("TPL-A", 2, 0L))
            .thenThrow(new BusinessException(ErrorCode.E10002));

        mvc(creation, templateService).perform(delete("/api/v1/plan-templates/TPL-A/versions/2")
                .header("X-User-Id", "1001"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").value(1));
        mvc(creation, templateService).perform(delete("/api/v1/plan-templates/TPL-A/versions/2"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("E10002"));
    }
}