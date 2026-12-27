package com.bank.cutplan.adapter.web.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.adapter.web.ws.PlanEvent;
import com.bank.cutplan.adapter.web.ws.PlanEventBus;
import com.bank.cutplan.application.task.ActualTimeCommand;
import com.bank.cutplan.application.task.CreateTaskCommand;
import com.bank.cutplan.application.task.TaskCommandService;
import com.bank.cutplan.application.task.TaskPageQueryService;
import com.bank.cutplan.application.task.TaskQueryService;
import com.bank.cutplan.application.task.TaskStructureService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 任务写入接口（A-02 新建 / A-03 更新 / A-04 删除 / A-05 移动 / A-06 批量排序）。
 *
 * <p>写入路径此前只有「路径变量能不能传到服务层」的冒烟测试，真正容易出事的三处没测：
 * 新建必须回 201 而不是 200、每次写都得广播一条事件（否则同计划的人看不到变化）、
 * 删除必须先查 planId 再删（删完就查不到，广播会推到错误的频道）。
 *
 * <p>事件总线用真实实现 + 固定时钟：断言直接看总线里留下了什么事件，
 * 比 Mockito verify 参数更能证明「推到了正确的计划频道、载荷带对了字段」。
 */
class TaskControllerWriteTest {

    private TaskCommandService commandService;
    private TaskQueryService queryService;
    private TaskStructureService structureService;
    private PlanEventBus bus;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        commandService = mock(TaskCommandService.class);
        queryService = mock(TaskQueryService.class);
        structureService = mock(TaskStructureService.class);
        bus = new PlanEventBus(Clock.fixed(Instant.parse("2026-12-18T10:00:00Z"), ZoneOffset.UTC));
        mockMvc = MockMvcBuilders
            .standaloneSetup(new TaskController(commandService, queryService, structureService, bus,
                mock(TaskPageQueryService.class)))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("A-02 新建：回 201，并把结构变化事件推到该计划")
    void createReturns201AndBroadcasts() throws Exception {
        when(commandService.create(any(CreateTaskCommand.class), eq(5001L)))
            .thenReturn(new TaskCommandService.TaskCreated(88L, "000088", "1.3", 1));

        mockMvc.perform(post("/api/v1/plans/7/tasks")
                .header("X-User-Id", "5001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"割接窗口确认\",\"milestone\":false,\"durationValue\":30,"
                    + "\"durationUnit\":\"MINUTE\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.taskPk").value(88))
            .andExpect(jsonPath("$.data.wbsCode").value("1.3"));

        String wire = eventWire(7L, PlanEvent.TASK_STRUCTURE_CHANGED);
        assertThat(wire).contains("\"taskPk\":88").contains("\"affectedTaskCount\":1")
            .contains("\"operatorId\":\"5001\"");
    }

    @Test
    @DisplayName("A-02 新建：不带身份头时 operatorId 是空串而不是 null")
    void createWithoutHeaderSendsBlankOperator() throws Exception {
        when(commandService.create(any(CreateTaskCommand.class), eq(null)))
            .thenReturn(new TaskCommandService.TaskCreated(89L, "000089", "1.4", 1));

        mockMvc.perform(post("/api/v1/plans/7/tasks")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"复核\",\"milestone\":false}"))
            .andExpect(status().isCreated());

        assertThat(eventWire(7L, PlanEvent.TASK_STRUCTURE_CHANGED))
            .contains("\"operatorId\":\"\"");
    }

    @Test
    @DisplayName("A-02 新建：名称为空被 DTO 校验拦住，一个服务调用都不发")
    void createRejectsBlankName() throws Exception {
        mockMvc.perform(post("/api/v1/plans/7/tasks")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"\"}"))
            .andExpect(status().isBadRequest());

        verify(commandService, org.mockito.Mockito.never())
            .create(any(CreateTaskCommand.class), any());
        assertThat(bus.currentSeq(7L)).isZero();
    }

    @Test
    @DisplayName("A-03 更新：事件推到 updated.planId()（不是路径里没有的计划号）")
    void updateBroadcastsToPlanFromResult() throws Exception {
        when(commandService.update(eq(88L), any(), eq(5001L)))
            .thenReturn(new TaskCommandService.TaskUpdated(88L, "1.3", 4, 7L));

        mockMvc.perform(patch("/api/v1/tasks/88")
                .header("X-User-Id", "5001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":3,\"name\":\"改名\",\"confirmFinished\":false}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.version").value(4));

        assertThat(eventWire(7L, PlanEvent.TASK_UPDATED))
            .contains("\"taskPk\":88").contains("\"version\":4");
    }

    @Test
    @DisplayName("清空截止日期（L-89）：version 传到服务层，事件推 TASK_UPDATED 到结果的计划")
    void clearDeadlinePassesVersionAndBroadcasts() throws Exception {
        when(commandService.clearDeadline(88L, 3, 5001L))
            .thenReturn(new TaskCommandService.TaskUpdated(88L, "1.3", 5, 7L));

        mockMvc.perform(delete("/api/v1/tasks/88/deadline")
                .header("X-User-Id", "5001")
                .param("version", "3"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.version").value(5));

        verify(commandService).clearDeadline(88L, 3, 5001L);
        assertThat(eventWire(7L, PlanEvent.TASK_UPDATED))
            .contains("\"taskPk\":88").contains("\"version\":5");
    }

    @Test
    @DisplayName("清空截止日期：缺 version 被拒，不调服务层（乐观锁入口保护）")
    void clearDeadlineRequiresVersion() throws Exception {
        mockMvc.perform(delete("/api/v1/tasks/88/deadline").header("X-User-Id", "5001"))
            .andExpect(status().isBadRequest());

        verify(commandService, org.mockito.Mockito.never())
            .clearDeadline(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyInt(),
                any());
        assertThat(bus.currentSeq(7L)).isZero();
    }

    @Test
    @DisplayName("实际时间（S-15b）：PATCH /actual 把 version/action/原因传到服务层并广播 TASK_UPDATED")
    void patchActualPassesCommandAndBroadcasts() throws Exception {
        when(commandService.applyActual(eq(88L), any(ActualTimeCommand.class), eq(5001L)))
            .thenReturn(new TaskCommandService.TaskUpdated(88L, "1.3", 5, 7L));

        mockMvc.perform(patch("/api/v1/tasks/88/actual")
                .header("X-User-Id", "5001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":3,\"action\":\"CORRECT\",\"reason\":\"补录\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.version").value(5));

        ArgumentCaptor<ActualTimeCommand> cap = ArgumentCaptor.forClass(ActualTimeCommand.class);
        verify(commandService).applyActual(eq(88L), cap.capture(), eq(5001L));
        assertThat(cap.getValue().version()).isEqualTo(3);
        assertThat(cap.getValue().kind()).isEqualTo(ActualTimeCommand.Kind.CORRECT);
        assertThat(cap.getValue().reason()).isEqualTo("补录");
        assertThat(eventWire(7L, PlanEvent.TASK_UPDATED))
            .contains("\"taskPk\":88").contains("\"version\":5");
    }

    @Test
    @DisplayName("停用/激活（S-16c）：PATCH /active 把 version/active 传到服务层，事件带 rescheduleRequired")
    void patchActivePassesFlagAndBroadcasts() throws Exception {
        when(commandService.setActive(88L, 3, true, 5001L))
            .thenReturn(new TaskCommandService.TaskActiveResult(88L, "1.3", 4, 7L,
                true, true));

        mockMvc.perform(patch("/api/v1/tasks/88/active")
                .header("X-User-Id", "5001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":3,\"active\":true}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.active").value(true))
            .andExpect(jsonPath("$.data.rescheduleRequired").value(true))
            .andExpect(jsonPath("$.data.version").value(4));

        verify(commandService).setActive(88L, 3, true, 5001L);
        assertThat(eventWire(7L, PlanEvent.TASK_UPDATED))
            .contains("\"taskPk\":88").contains("\"rescheduleRequired\":true");
    }

    @Test
    @DisplayName("停用/激活：缺 active 被校验拦住，不调服务层也不广播")
    void patchActiveRequiresActiveFlag() throws Exception {
        mockMvc.perform(patch("/api/v1/tasks/88/active")
                .header("X-User-Id", "5001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":3}"))
            .andExpect(status().isBadRequest());

        verify(commandService, org.mockito.Mockito.never()).setActive(
            org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyInt(),
            org.mockito.ArgumentMatchers.anyBoolean(), any());
        assertThat(bus.currentSeq(7L)).isZero();
    }

    @Test
    @DisplayName("实际时间（S-15b）：缺 action 被校验拦住，不调服务层也不广播")
    void patchActualRequiresAction() throws Exception {
        mockMvc.perform(patch("/api/v1/tasks/88/actual")
                .header("X-User-Id", "5001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":3}"))
            .andExpect(status().isBadRequest());

        verify(commandService, org.mockito.Mockito.never()).applyActual(
            org.mockito.ArgumentMatchers.anyLong(), any(), any());
        assertThat(bus.currentSeq(7L)).isZero();
    }

    @Test
    @DisplayName("A-03 更新：缺 version 被校验拦住（并发校验的入口保护）")
    void updateRequiresVersion() throws Exception {
        mockMvc.perform(patch("/api/v1/tasks/88")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"改名\",\"confirmFinished\":false}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("A-04 删除：先查 planId 再删，事件推到该计划并带受影响条数")
    void deleteResolvesPlanBeforeDeleting() throws Exception {
        when(queryService.planIdOf(88L)).thenReturn(7L);
        when(commandService.delete(88L)).thenReturn(3);

        mockMvc.perform(delete("/api/v1/tasks/88").header("X-User-Id", "5001"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.affectedTaskCount").value(3));

        verify(queryService).planIdOf(88L);
        assertThat(eventWire(7L, PlanEvent.TASK_STRUCTURE_CHANGED))
            .contains("\"affectedTaskCount\":3").contains("\"deletedTaskPk\":88");
    }

    @Test
    @DisplayName("A-05 移动：路径 taskPk 与命令体都传到位，事件带新 WBS 与影响条数")
    void moveBroadcastsNewWbs() throws Exception {
        when(queryService.planIdOf(88L)).thenReturn(7L);
        when(structureService.move(eq(88L), any(), eq(5001L)))
            .thenReturn(new TaskStructureService.TaskMoved(88L, "1.2.3", 5));

        mockMvc.perform(post("/api/v1/tasks/88/move")
                .header("X-User-Id", "5001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"newParentPk\":12,\"newSortNo\":3,\"expectedVersion\":4}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.wbsCode").value("1.2.3"));

        ArgumentCaptor<com.bank.cutplan.application.task.MoveTaskCommand> captor =
            ArgumentCaptor.forClass(com.bank.cutplan.application.task.MoveTaskCommand.class);
        verify(structureService).move(eq(88L), captor.capture(), eq(5001L));
        assertThat(captor.getValue().newParentPk()).isEqualTo(12L);
        assertThat(captor.getValue().newSortNo()).isEqualTo(3);
        assertThat(eventWire(7L, PlanEvent.TASK_STRUCTURE_CHANGED))
            .contains("\"wbsCode\":\"1.2.3\"").contains("\"affectedTaskCount\":5");
    }

    @Test
    @DisplayName("A-06 批量排序：顺序原样传到服务层，空的 orderedTaskPks 被拦")
    void reorderPassesOrderAndRejectsEmpty() throws Exception {
        when(structureService.reorder(eq(7L), any(), any()))
            .thenReturn(new TaskStructureService.ReorderResult(3));

        mockMvc.perform(post("/api/v1/plans/7/tasks/reorder")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"orderedTaskPks\":[3,1,2]}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.affectedTaskCount").value(3));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Long>> orderCaptor = ArgumentCaptor.forClass(List.class);
        verify(structureService).reorder(eq(7L), any(), orderCaptor.capture());
        assertThat(orderCaptor.getValue()).containsExactly(3L, 1L, 2L);
        assertThat(eventWire(7L, PlanEvent.TASK_STRUCTURE_CHANGED))
            .as("顶级排序的 parentPk 必须是 0，不能把 null 塞进事件载荷")
            .contains("\"parentPk\":0").contains("\"affectedTaskCount\":3");

        mockMvc.perform(post("/api/v1/plans/7/tasks/reorder")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"orderedTaskPks\":[]}"))
            .andExpect(status().isBadRequest());
    }

    /** 从总线缓冲里取最后一条该类型事件，序列化成线上报文便于断言字段。 */
    private String eventWire(long planId, String type) {
        long seq = bus.currentSeq(planId);
        assertThat(seq).as("计划 %s 应当收到过事件", planId).isPositive();
        var resume = bus.resume(planId, seq - 1);
        assertThat(resume.replay()).as("补发不应断档").isNotNull();
        PlanEvent last = resume.replay().stream()
            .filter(e -> e.type().equals(type))
            .reduce((a, b) -> b)
            .orElseThrow(() -> new AssertionError("没有 " + type + " 事件"));
        try {
            return MAPPER.writeValueAsString(last.toWire());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
        new com.fasterxml.jackson.databind.ObjectMapper();
}