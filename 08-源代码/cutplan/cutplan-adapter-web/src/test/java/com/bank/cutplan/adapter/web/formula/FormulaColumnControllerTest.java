package com.bank.cutplan.adapter.web.formula;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.formula.FormulaAggregateService;
import com.bank.cutplan.application.formula.FormulaColumnCommand;
import com.bank.cutplan.application.formula.FormulaColumnSaveResult;
import com.bank.cutplan.application.formula.FormulaColumnService;
import com.bank.cutplan.application.formula.FormulaColumnView;
import com.bank.cutplan.application.formula.FormulaEvaluationResult;
import com.bank.cutplan.application.formula.FormulaEvaluationService;
import com.bank.cutplan.application.formula.FormulaRow;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 自定义公式列接口（T-S5-02 补，A-18 / A-19）。
 *
 * <p>这个接口此前零覆盖，而它有两处「静默错」的风险：
 * 保存时列顺序就是展示顺序（顺序错了没人报错，只是列排错），
 * 求值时 {@code limit} 只截列表头不截数据（截错会让前端拼出对不上的表格）。
 * 下面的用例把这两条钉住。
 */
class FormulaColumnControllerTest {

    private FormulaColumnService columnService;
    private FormulaEvaluationService evaluationService;
    private FormulaAggregateService aggregateService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        columnService = mock(FormulaColumnService.class);
        evaluationService = mock(FormulaEvaluationService.class);
        aggregateService = mock(FormulaAggregateService.class);
        mockMvc = MockMvcBuilders
            .standaloneSetup(new FormulaColumnController(columnService, evaluationService,
                aggregateService))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("A-18 查询：把服务返回的列原样透出，含公式原文与版本")
    void listsColumns() throws Exception {
        when(columnService.list(7L)).thenReturn(List.of(view(1L, "c_days", 1)));

        mockMvc.perform(get("/api/v1/plans/7/formula-columns"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].fieldKey").value("c_days"))
            .andExpect(jsonPath("$.data[0].formulaVersion").value(2));
    }

    @Test
    @DisplayName("A-18 保存：请求体顺序即命令顺序（展示顺序靠它），decimals 缺省补 0")
    void savesInRequestBodyOrder() throws Exception {
        when(columnService.save(eq(7L), anyList(), eq(5001L))).thenReturn(
            new FormulaColumnSaveResult(List.of(view(1L, "c_b", 2)), "第 1 列引用了已删除的列"));

        mockMvc.perform(put("/api/v1/plans/7/formula-columns")
                .header("X-User-Id", "5001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"columns\":["
                    + "{\"fieldKey\":\"c_b\",\"fieldName\":\"B\",\"expression\":\"1+1\",\"decimals\":2},"
                    + "{\"fieldKey\":\"c_a\",\"fieldName\":\"A\",\"expression\":\"2+2\"}]}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.columns[0].fieldKey").value("c_b"))
            .andExpect(jsonPath("$.data.warning").value("第 1 列引用了已删除的列"));

        ArgumentCaptor<List<FormulaColumnCommand>> captor = ArgumentCaptor.forClass(List.class);
        verify(columnService).save(eq(7L), captor.capture(), eq(5001L));
        List<FormulaColumnCommand> sent = captor.getValue();
        org.assertj.core.api.Assertions.assertThat(sent)
            .extracting(FormulaColumnCommand::fieldKey)
            .containsExactly("c_b", "c_a");
        org.assertj.core.api.Assertions.assertThat(sent.get(1).decimals()).isZero();
    }

    @Test
    @DisplayName("保存：摘要取值规则逐列透传；未传的列保持 null 由应用层回落 SELF")
    void passesSummaryRuleThrough() throws Exception {
        when(columnService.save(eq(7L), anyList(), eq(5001L))).thenReturn(
            new FormulaColumnSaveResult(List.of(view(1L, "agg", 2)), null));

        mockMvc.perform(put("/api/v1/plans/7/formula-columns")
                .header("X-User-Id", "5001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"columns\":["
                    + "{\"fieldKey\":\"agg\",\"fieldName\":\"A\",\"expression\":\"1+1\","
                    + "\"decimals\":2,\"summaryRule\":\"AGGREGATE\","
                    + "\"summaryAggregation\":\"MAX\"},"
                    + "{\"fieldKey\":\"own\",\"fieldName\":\"B\",\"expression\":\"2+2\"}]}"))
            .andExpect(status().isOk());

        ArgumentCaptor<List<FormulaColumnCommand>> captor = ArgumentCaptor.forClass(List.class);
        verify(columnService).save(eq(7L), captor.capture(), eq(5001L));
        List<FormulaColumnCommand> sent = captor.getValue();
        org.assertj.core.api.Assertions.assertThat(sent.get(0).summaryRule())
            .isEqualTo("AGGREGATE");
        org.assertj.core.api.Assertions.assertThat(sent.get(0).summaryAggregation())
            .isEqualTo("MAX");
        org.assertj.core.api.Assertions.assertThat(sent.get(1).summaryRule()).isNull();
    }

    @Test
    @DisplayName("A-18 保存：不带身份头按 0 传下去，由应用层决定拒还是拒")
    void savesWithZeroOperatorWhenHeaderMissing() throws Exception {
        when(columnService.save(eq(7L), anyList(), eq(0L)))
            .thenReturn(new FormulaColumnSaveResult(List.of(), null));

        mockMvc.perform(put("/api/v1/plans/7/formula-columns")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"columns\":[]}"))
            .andExpect(status().isOk());
    }

    @Test
    @DisplayName("A-18 保存：请求体不写 columns 视为清空，不抛空指针")
    void treatsMissingColumnsAsEmpty() throws Exception {
        when(columnService.save(eq(7L), anyList(), eq(5001L)))
            .thenReturn(new FormulaColumnSaveResult(List.of(), null));

        mockMvc.perform(put("/api/v1/plans/7/formula-columns")
                .header("X-User-Id", "5001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.columns.length()").value(0));
    }

    @Test
    @DisplayName("A-19 求值：limit=1 只留第一列表头与数据，并标记 truncated")
    void limitsColumnsAndRowsTogether() throws Exception {
        when(evaluationService.evaluate(7L)).thenReturn(result());

        mockMvc.perform(get("/api/v1/plans/7/formula-columns/values").param("limit", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.columns.length()").value(1))
            .andExpect(jsonPath("$.data.columns[0].fieldKey").value("c_a"))
            .andExpect(jsonPath("$.data.rows[0].values.c_a").value(11))
            .andExpect(jsonPath("$.data.rows[0].values.c_b").doesNotExist())
            .andExpect(jsonPath("$.data.truncated").value(true))
            .andExpect(jsonPath("$.data.failedCells").value(2));
    }

    @Test
    @DisplayName("A-19 求值：limit 大于列数时全给，不算截断")
    void doesNotMarkTruncatedWhenLimitExceedsColumns() throws Exception {
        when(evaluationService.evaluate(7L)).thenReturn(result());

        mockMvc.perform(get("/api/v1/plans/7/formula-columns/values").param("limit", "99"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.columns.length()").value(2))
            .andExpect(jsonPath("$.data.truncated").value(false));
    }

    @Test
    @DisplayName("A-19 求值：all=true 忽略 limit（导出/调试用）")
    void ignoresLimitWhenAllRequested() throws Exception {
        when(evaluationService.evaluate(7L)).thenReturn(result());

        mockMvc.perform(get("/api/v1/plans/7/formula-columns/values")
                .param("limit", "1")
                .param("all", "true"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.columns.length()").value(2))
            .andExpect(jsonPath("$.data.truncated").value(false));
    }

    @Test
    @DisplayName("A-19 求值：limit=0 视为未传，给全部列")
    void treatsNonPositiveLimitAsNoLimit() throws Exception {
        when(evaluationService.evaluate(7L)).thenReturn(result());

        mockMvc.perform(get("/api/v1/plans/7/formula-columns/values").param("limit", "0"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.columns.length()").value(2));
    }

    @Test
    @DisplayName("A-19 求值：某行某列算不出来时只缺那一格，行仍在")
    void keepsRowWhenOneCellMissing() throws Exception {
        when(evaluationService.evaluate(7L)).thenReturn(result());

        mockMvc.perform(get("/api/v1/plans/7/formula-columns/values"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rows.length()").value(2))
            .andExpect(jsonPath("$.data.rows[1].taskId").value("000002"))
            .andExpect(jsonPath("$.data.rows[1].values.c_a").doesNotExist())
            .andExpect(jsonPath("$.data.rows[1].failures.c_a")
                .value("公式引用了不存在的字段：plan_start"));
    }

    @Test
    @DisplayName("A-19 求值：失败原因与被截掉的列同过滤，limit=1 不泄 c_b 的失败")
    void filtersFailuresWithLimit() throws Exception {
        when(evaluationService.evaluate(7L)).thenReturn(result());

        mockMvc.perform(get("/api/v1/plans/7/formula-columns/values").param("limit", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rows[1].failures.c_a")
                .value("公式引用了不存在的字段：plan_start"))
            .andExpect(jsonPath("$.data.rows[1].failures.c_b").doesNotExist());
    }

    @Test
    @DisplayName("汇总行：范围/聚合方式原样透传，响应带基数与失败数")
    void returnsSummaryWithCardinality() throws Exception {
        when(aggregateService.summarize(eq(7L), eq("ALL"), isNull(), eq(Map.of("c_a", "SUM"))))
            .thenReturn(new FormulaAggregateService.AggregateResult("ALL", 2,
                List.of(new FormulaAggregateService.ColumnSummary("c_a", "列A", "SUM",
                    new BigDecimal("11.00"), 1, 1, 2))));

        mockMvc.perform(post("/api/v1/plans/7/formula-columns/summary")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scope\":\"ALL\",\"aggregations\":{\"c_a\":\"SUM\"}}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.scope").value("ALL"))
            .andExpect(jsonPath("$.data.totalRows").value(2))
            .andExpect(jsonPath("$.data.columns[0].fieldKey").value("c_a"))
            .andExpect(jsonPath("$.data.columns[0].value").value(11.00))
            .andExpect(jsonPath("$.data.columns[0].counted").value(1))
            .andExpect(jsonPath("$.data.columns[0].failed").value(1))
            .andExpect(jsonPath("$.data.columns[0].total").value(2));
    }

    @Test
    @DisplayName("汇总行：未显式给范围时 400 + E10001，不默认全部")
    void rejectsSummaryWithoutScope() throws Exception {
        when(aggregateService.summarize(eq(7L), isNull(), isNull(), isNull()))
            .thenThrow(new BusinessException(ErrorCode.E10001, "聚合范围必须显式指定"));

        mockMvc.perform(post("/api/v1/plans/7/formula-columns/summary")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
    }

    private static FormulaEvaluationResult result() {
        Map<String, BigDecimal> firstRow = new LinkedHashMap<>();
        firstRow.put("c_a", new BigDecimal("11"));
        firstRow.put("c_b", new BigDecimal("22"));
        return new FormulaEvaluationResult(
            List.of(view(1L, "c_a", 1), view(2L, "c_b", 2)),
            List.of(new FormulaRow(11L, "000001", firstRow, 0, Map.of()),
                new FormulaRow(12L, "000002", Map.of(), 2,
                    Map.of("c_a", "公式引用了不存在的字段：plan_start",
                        "c_b", "公式表达式语法错误：除数为 0"))),
            2);
    }

    private static FormulaColumnView view(long id, String fieldKey, int sortNo) {
        return new FormulaColumnView(id, fieldKey, fieldKey.toUpperCase(), "1+1", 2, sortNo, 2);
    }
}
