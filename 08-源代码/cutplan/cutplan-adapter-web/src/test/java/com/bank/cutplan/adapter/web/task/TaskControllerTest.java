package com.bank.cutplan.adapter.web.task;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.task.TaskCommandService;
import com.bank.cutplan.application.task.TaskPageQueryService;
import com.bank.cutplan.application.task.TaskQueryService;
import com.bank.cutplan.application.task.TaskStructureService;
import com.bank.cutplan.task.domain.query.TaskGroup;
import com.bank.cutplan.task.domain.query.TaskQueryCriteria;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 任务接口的路径变量冒烟测试（T-S2-11 补）。
 *
 * <p>存在的理由：父 pom 早先没开编译器的 {@code -parameters} 开关，
 * 而 Spring MVC 的 {@code @PathVariable} 在不写参数名时靠反射取参数名，
 * 取不到就在运行时抛 IllegalArgumentException——**每个带路径变量的请求全挂**，
 * 但编译与单测都发现不了（此前控制器没有任何测试）。
 *
 * <p>这类缺陷只能靠真正打一次 HTTP 来发现，所以这里只锁一件事：
 * 路径变量能正确传到服务层。
 */
class TaskControllerTest {

    private TaskCommandService commandService;
    private TaskQueryService queryService;
    private TaskStructureService structureService;
    private TaskPageQueryService pageQueryService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        commandService = mock(TaskCommandService.class);
        queryService = mock(TaskQueryService.class);
        structureService = mock(TaskStructureService.class);
        pageQueryService = mock(TaskPageQueryService.class);
        mockMvc = MockMvcBuilders
            .standaloneSetup(new TaskController(commandService, queryService, structureService,
                new com.bank.cutplan.adapter.web.ws.PlanEventBus(), pageQueryService))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("A-01 树查询：路径变量 planId 传到服务层（-parameters 生效的护栏）")
    void treeQueryReceivesPlanId() throws Exception {
        when(queryService.children(eq(1L), any())).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/plans/1/tasks/tree"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"));

        verify(queryService).children(eq(1L), eq(null));
    }

    @Test
    @DisplayName("A-01 树查询：parentPk 作为查询参数透传")
    void treeQueryReceivesParentPk() throws Exception {
        when(queryService.children(eq(1L), any())).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/plans/1/tasks/tree").param("parentPk", "42"))
            .andExpect(status().isOk());

        verify(queryService).children(eq(1L), eq(42L));
    }

    @Test
    @DisplayName("S-06c 列表无参：走旧全量查询、page/size 为 null（旧客户端形状不变）")
    void listWithoutParamsKeepsLegacyShape() throws Exception {
        when(queryService.list(1L)).thenReturn(new TaskQueryService.TaskList(0, List.of()));

        mockMvc.perform(get("/api/v1/plans/1/tasks"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(0))
            .andExpect(jsonPath("$.data.items").isArray())
            .andExpect(jsonPath("$.data.page").isEmpty())
            .andExpect(jsonPath("$.data.size").isEmpty());

        verifyNoInteractions(pageQueryService);
    }

    @Test
    @DisplayName("S-06c 列表带参：筛选/排序/分页原样进条件对象，响应带 page/size")
    void listWithParamsBuildsCriteria() throws Exception {
        when(pageQueryService.page(eq(1L), any()))
            .thenReturn(new TaskPageQueryService.TaskPage(42, 1, 20, List.of()));
        ArgumentCaptor<TaskQueryCriteria> cap = ArgumentCaptor.forClass(TaskQueryCriteria.class);

        mockMvc.perform(get("/api/v1/plans/1/tasks")
                .param("status", "IN_PROGRESS, DONE")
                .param("ownerId", "7")
                .param("stageId", "3")
                .param("milestone", "true")
                .param("timeLocked", "false")
                .param("critical", "TRUE")
                .param("startFrom", "2026-01-01T00:00:00Z")
                .param("startTo", "2026-01-31T23:59:59+08:00")
                .param("deadlineFrom", "2026-02-01T00:00:00Z")
                .param("deadlineTo", "2026-02-28T00:00:00Z")
                .param("sort", "start:desc,duration")
                .param("page", "2")
                .param("size", "20"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(42))
            .andExpect(jsonPath("$.data.page").value(1))
            .andExpect(jsonPath("$.data.size").value(20));

        verify(pageQueryService).page(eq(1L), cap.capture());
        TaskQueryCriteria c = cap.getValue();
        assertEquals(List.of("IN_PROGRESS", "DONE"), c.filters().statuses());
        assertEquals(7L, c.filters().ownerId());
        assertEquals(3L, c.filters().stageId());
        assertTrue(c.filters().milestone());
        assertFalse(c.filters().timeLocked());
        assertTrue(c.filters().critical());
        assertEquals(Instant.parse("2026-01-01T00:00:00Z"), c.filters().planStart().from());
        assertEquals(Instant.parse("2026-01-31T15:59:59Z"), c.filters().planStart().to());
        assertEquals(Instant.parse("2026-02-01T00:00:00Z"), c.filters().deadline().from());
        assertEquals(2, c.sort().size());
        assertEquals(TaskQueryCriteria.Field.START, c.sort().get(0).field());
        assertTrue(c.sort().get(0).desc());
        assertEquals(TaskQueryCriteria.Field.DURATION, c.sort().get(1).field());
        assertFalse(c.sort().get(1).desc());
        assertEquals(2, c.page().page());
        assertEquals(20, c.page().size());
        verifyNoInteractions(queryService);
    }

    @Test
    @DisplayName("S-06c 只传 page 不传 size：视为不分页（page/size 回 null）")
    void pageWithoutSizeIsUnpaged() throws Exception {
        when(pageQueryService.page(eq(1L), any()))
            .thenReturn(new TaskPageQueryService.TaskPage(0, null, null, List.of()));
        ArgumentCaptor<TaskQueryCriteria> cap = ArgumentCaptor.forClass(TaskQueryCriteria.class);

        mockMvc.perform(get("/api/v1/plans/1/tasks").param("page", "3"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.page").isEmpty());

        verify(pageQueryService).page(eq(1L), cap.capture());
        assertFalse(cap.getValue().paged());
        assertNull(cap.getValue().filters().ownerId());
    }

    @Test
    @DisplayName("S-06c 非法参数一律 400 E10001（排序字段/布尔/时间/数字），不静默忽略")
    void invalidParamsRejected() throws Exception {
        mockMvc.perform(get("/api/v1/plans/1/tasks").param("sort", "password:asc"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        mockMvc.perform(get("/api/v1/plans/1/tasks").param("sort", "start:sideways"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        mockMvc.perform(get("/api/v1/plans/1/tasks").param("milestone", "1"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        mockMvc.perform(get("/api/v1/plans/1/tasks").param("startFrom", "2026-01-01 10:00"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        mockMvc.perform(get("/api/v1/plans/1/tasks").param("size", "many"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        verifyNoInteractions(pageQueryService);
    }

    @Test
    @DisplayName("S-06c2 状态取值限枚举：拼错（含列表中一项）400 E10001，不静默出空表；小写归一化")
    void statusMustBeKnownEnum() throws Exception {
        mockMvc.perform(get("/api/v1/plans/1/tasks").param("status", "IN_PROGRES"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        mockMvc.perform(get("/api/v1/plans/1/tasks").param("status", "DONE,FINISHED"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        verifyNoInteractions(pageQueryService);

        when(pageQueryService.page(eq(1L), any()))
            .thenReturn(new TaskPageQueryService.TaskPage(0, 1, 20, List.of()));
        ArgumentCaptor<TaskQueryCriteria> cap = ArgumentCaptor.forClass(TaskQueryCriteria.class);
        mockMvc.perform(get("/api/v1/plans/1/tasks").param("status", " in_progress ,done"))
            .andExpect(status().isOk());
        verify(pageQueryService).page(eq(1L), cap.capture());
        assertEquals(List.of("IN_PROGRESS", "DONE"), cap.getValue().filters().statuses());
    }

    @Test
    @DisplayName("S-32a keyword 下推服务端：去首尾空白进条件对象")
    void keywordTrimmedIntoCriteria() throws Exception {
        when(pageQueryService.page(eq(1L), any()))
            .thenReturn(new TaskPageQueryService.TaskPage(0, 1, 20, List.of()));
        ArgumentCaptor<TaskQueryCriteria> cap = ArgumentCaptor.forClass(TaskQueryCriteria.class);

        mockMvc.perform(get("/api/v1/plans/1/tasks").param("keyword", "  支付  "))
            .andExpect(status().isOk());

        verify(pageQueryService).page(eq(1L), cap.capture());
        assertEquals("支付", cap.getValue().keyword());
    }

    @Test
    @DisplayName("S-32a keyword 超长 400 E10001（不静默截断成一次全表扫描）")
    void keywordTooLongRejected() throws Exception {
        mockMvc.perform(get("/api/v1/plans/1/tasks").param("keyword", "x".repeat(101)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        verifyNoInteractions(pageQueryService);
    }

    @Test
    @DisplayName("S-36a cfKey 下推服务端：列键去空白、值为空即只要求该列有值")
    void customFieldIntoCriteria() throws Exception {
        when(pageQueryService.page(eq(1L), any()))
            .thenReturn(new TaskPageQueryService.TaskPage(0, 1, 20, List.of()));
        ArgumentCaptor<TaskQueryCriteria> cap = ArgumentCaptor.forClass(TaskQueryCriteria.class);

        mockMvc.perform(get("/api/v1/plans/1/tasks").param("cfKey", "  vendor "))
            .andExpect(status().isOk());

        verify(pageQueryService).page(eq(1L), cap.capture());
        assertEquals("vendor", cap.getValue().customField().key());
        assertNull(cap.getValue().customField().value());
    }

    @Test
    @DisplayName("S-36a 只给 cfValue 不给 cfKey 400 E10001（静默丢条件会让页面照常出全部行）")
    void customFieldValueWithoutKeyRejected() throws Exception {
        mockMvc.perform(get("/api/v1/plans/1/tasks").param("cfValue", "华"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        verifyNoInteractions(pageQueryService);
    }

    @Test
    @DisplayName("S-36a cfKey 超 50 字符 400 E10001（不截断当一次全表扫描）")
    void customFieldKeyTooLongRejected() throws Exception {
        mockMvc.perform(get("/api/v1/plans/1/tasks").param("cfKey", "k".repeat(51)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        verifyNoInteractions(pageQueryService);
    }

    @Test
    @DisplayName("S-06d2 带 groupBy=owner：小计按同一筛选条件算并挂进响应；未带 groupBy 时 groups 为 null")
    void groupByOwnerAttachesGroups() throws Exception {
        when(pageQueryService.page(eq(1L), any()))
            .thenReturn(new TaskPageQueryService.TaskPage(2, 1, 20, List.of()));
        when(pageQueryService.groups(eq(1L), any(), eq(TaskGroup.GroupBy.OWNER)))
            .thenReturn(List.of(TaskGroup.of(TaskGroup.GroupBy.OWNER, "7", 2, 120, 6000)));
        ArgumentCaptor<TaskQueryCriteria> cap = ArgumentCaptor.forClass(TaskQueryCriteria.class);

        mockMvc.perform(get("/api/v1/plans/1/tasks")
                .param("ownerId", "7").param("page", "1").param("size", "20")
                .param("groupBy", " Owner "))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(2))
            .andExpect(jsonPath("$.data.items").isArray())
            .andExpect(jsonPath("$.data.groups[0].key").value("7"))
            .andExpect(jsonPath("$.data.groups[0].durationSumMinutes").value(120))
            .andExpect(jsonPath("$.data.groups[0].progressWeightedPct").value(50));

        verify(pageQueryService).groups(eq(1L), cap.capture(), eq(TaskGroup.GroupBy.OWNER));
        // 小计与列表同一份筛选条件（分页只影响 items）
        assertEquals(7L, cap.getValue().filters().ownerId());
        assertEquals(20, cap.getValue().page().size());

        when(pageQueryService.page(eq(1L), any()))
            .thenReturn(new TaskPageQueryService.TaskPage(2, 1, 20, List.of()));
        mockMvc.perform(get("/api/v1/plans/1/tasks").param("page", "1").param("size", "20"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.groups").doesNotExist());
        verify(pageQueryService, org.mockito.Mockito.times(1)).groups(eq(1L), any(), any());
    }

    @Test
    @DisplayName("S-40 groupBy=customField 走自定义列分组（列键下推、不去碰白名单 groups）；缺列键/超长 400 且不打库")
    void groupByCustomFieldAttachesGroups() throws Exception {
        when(pageQueryService.page(eq(1L), any()))
            .thenReturn(new TaskPageQueryService.TaskPage(3, 1, 20, List.of()));
        when(pageQueryService.groupsByCustomField(eq(1L), any(), eq("cf_region")))
            .thenReturn(List.of(TaskGroup.of(TaskGroup.GroupBy.CUSTOM_FIELD, null, 1, 60, 3000)));

        mockMvc.perform(get("/api/v1/plans/1/tasks")
                .param("page", "1").param("size", "20")
                .param("groupBy", " CustomField ").param("groupFieldKey", " cf_region "))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.groups[0].groupBy").value("CUSTOM_FIELD"))
            .andExpect(jsonPath("$.data.groups[0].key").doesNotExist())
            .andExpect(jsonPath("$.data.groups[0].count").value(1));
        verify(pageQueryService, org.mockito.Mockito.never())
            .groups(eq(1L), any(), any());

        mockMvc.perform(get("/api/v1/plans/1/tasks").param("groupBy", "customField"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        mockMvc.perform(get("/api/v1/plans/1/tasks")
                .param("groupBy", "customField").param("groupFieldKey", "x".repeat(51)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        verify(pageQueryService, org.mockito.Mockito.times(1)).page(eq(1L), any());
    }

    @Test
    @DisplayName("S-06d2 非法 groupBy 400 E10001，不先打库；空库返回空 groups 数组而非 null")
    void groupByRejectsUnknownValue() throws Exception {
        mockMvc.perform(get("/api/v1/plans/1/tasks").param("groupBy", "priority"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        mockMvc.perform(get("/api/v1/plans/1/tasks").param("groupBy", "stage,owner"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        verifyNoInteractions(pageQueryService);

        when(pageQueryService.page(eq(1L), any()))
            .thenReturn(new TaskPageQueryService.TaskPage(0, null, null, List.of()));
        when(pageQueryService.groups(eq(1L), any(), eq(TaskGroup.GroupBy.STATUS)))
            .thenReturn(List.of());
        mockMvc.perform(get("/api/v1/plans/1/tasks").param("groupBy", "status"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.groups").isArray())
            .andExpect(jsonPath("$.data.groups").isEmpty());
    }

    @Test
    @DisplayName("S-43b cfValue 超 100 字符 400 E10001（截断成「没搜到」是静默错）")
    void customFieldValueTooLongRejected() throws Exception {
        mockMvc.perform(get("/api/v1/plans/1/tasks").param("cfKey", "vendor")
                .param("cfValue", "华".repeat(101)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        verifyNoInteractions(pageQueryService);
    }

    @Test
    @DisplayName("S-43b 已知参数全为空白：等同无参走旧全量，不误判成已带筛选")
    void blankOnlyParamsFallBackToLegacyList() throws Exception {
        when(queryService.list(1L)).thenReturn(new TaskQueryService.TaskList(0, List.of()));

        mockMvc.perform(get("/api/v1/plans/1/tasks").param("cfKey", "  ").param("cfValue", " "))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.page").isEmpty());

        verifyNoInteractions(pageQueryService);
    }

    @Test
    @DisplayName("S-43b 带偏移的时间参数按偏移换算成 UTC（前端发 +08:00 形态）")
    void offsetDateTimeParamParsed() throws Exception {
        when(pageQueryService.page(eq(1L), any()))
            .thenReturn(new TaskPageQueryService.TaskPage(0, 1, 20, List.of()));
        ArgumentCaptor<TaskQueryCriteria> cap = ArgumentCaptor.forClass(TaskQueryCriteria.class);

        mockMvc.perform(get("/api/v1/plans/1/tasks")
                .param("deadlineFrom", "2026-01-01T00:00:00+08:00"))
            .andExpect(status().isOk());

        verify(pageQueryService).page(eq(1L), cap.capture());
        assertEquals(Instant.parse("2025-12-31T16:00:00Z"),
            cap.getValue().filters().deadline().from());
    }
}
