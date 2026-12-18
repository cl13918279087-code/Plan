package com.bank.cutplan.adapter.web.plan;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanListRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 计划只读查询接口（D-13 / T-S5-05 补）。
 *
 * <p>这个接口此前完全没有测试，而它同时管三件容易错的事：
 * 分页偏移量怎么算、没有身份时给 401 还是 403、列表行的时间字段为空时会不会抛空指针。
 * 尤其第一件：{@code (page-1)*size} 算错不会报错，只会让第 2 页永远重复第 1 页的内容。
 */
class PlanQueryControllerTest {

    private PlanRepository planRepository;
    private PlanListRepository planListRepository;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        planRepository = mock(PlanRepository.class);
        planListRepository = mock(PlanListRepository.class);
        mockMvc = MockMvcBuilders
            .standaloneSetup(new PlanQueryController(planRepository, planListRepository))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("不带身份头：401 E10002，且一个库查询都不发")
    void rejectsAnonymousWithoutHittingRepository() throws Exception {
        mockMvc.perform(get("/api/v1/plans"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("E10002"));

        verify(planListRepository, never()).findByMember(0L, 0, 20);
    }

    @Test
    @DisplayName("身份头解不开（不是数字）：同样按未登录拒，不把解析异常泄出去")
    void rejectsUnparsableUserId() throws Exception {
        mockMvc.perform(get("/api/v1/plans").header("X-User-Id", "abc"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("E10002"));
    }

    @Test
    @DisplayName("第 3 页每页 10 条：偏移量是 20，不是 3 或 30")
    void computesOffsetFromPageAndSize() throws Exception {
        when(planListRepository.findByMember(eq(5001L), eq(20), eq(10)))
            .thenReturn(List.of(summary(1L, "BATCH-A", "2026-12-20T01:00:00Z")));
        when(planListRepository.countByMember(5001L)).thenReturn(21L);

        mockMvc.perform(get("/api/v1/plans")
                .header("X-User-Id", "5001")
                .param("page", "3")
                .param("size", "10"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(21))
            .andExpect(jsonPath("$.data.items.length()").value(1))
            .andExpect(jsonPath("$.data.items[0].id").value(1))
            .andExpect(jsonPath("$.data.items[0].role").value("OWNER"))
            .andExpect(jsonPath("$.data.items[0].cutoverStart").value("2026-12-20T01:00:00Z"));
    }

    @Test
    @DisplayName("列表行的时间字段为空：给 null 而不是抛空指针")
    void toleratesNullCutoverWindow() throws Exception {
        when(planListRepository.findByMember(eq(5001L), eq(0), eq(20)))
            .thenReturn(List.of(summary(2L, null, null)));
        when(planListRepository.countByMember(5001L)).thenReturn(1L);

        mockMvc.perform(get("/api/v1/plans").header("X-User-Id", "5001"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].cutoverStart").doesNotExist())
            .andExpect(jsonPath("$.data.items[0].cutoverFinish").doesNotExist());
    }

    @Test
    @DisplayName("size 超过 100 被参数校验拦住，不会变成拉全表")
    void rejectsOversizedPage() throws Exception {
        mockMvc.perform(get("/api/v1/plans")
                .header("X-User-Id", "5001")
                .param("size", "101"))
            .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("计划详情：字段取自已加载的计划，状态给枚举名")
    void returnsPlanDetail() throws Exception {
        Plan plan = plan();
        when(planRepository.findById(7L)).thenReturn(Optional.of(plan));

        mockMvc.perform(get("/api/v1/plans/7"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.planCode").value("BATCH-A"))
            .andExpect(jsonPath("$.data.planName").value("第一批"))
            .andExpect(jsonPath("$.data.status").value("DRAFT"))
            .andExpect(jsonPath("$.data.calendarId").value(3))
            .andExpect(jsonPath("$.data.cutoverStart").value("2026-12-20T01:00:00Z"));
    }

    @Test
    @DisplayName("计划不存在：404 E20002")
    void returns404WhenPlanMissing() throws Exception {
        when(planRepository.findById(404L)).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/v1/plans/404"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("E20002"));
    }

    private static PlanListRepository.PlanSummary summary(Long id, String batchNo, String start) {
        Instant s = start == null ? null : Instant.parse(start);
        return new PlanListRepository.PlanSummary(id, "BATCH-A", "第一批", batchNo,
            s, s == null ? null : s.plusSeconds(3600), "DRAFT", "OWNER");
    }

    private static Plan plan() {
        Plan p = Plan.create("BATCH-A", "第一批", "B-01",
            TimeRange.of(Instant.parse("2026-12-20T01:00:00Z"),
                Instant.parse("2026-12-20T02:00:00Z")),
            3L);
        p.restoreIdentity(7L, PlanStatus.DRAFT, 1L);
        return p;
    }
}
