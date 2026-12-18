package com.bank.cutplan.adapter.web.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.adapter.web.ws.PlanEvent;
import com.bank.cutplan.adapter.web.ws.PlanEventBus;
import com.bank.cutplan.application.schedule.ApplyResult;
import com.bank.cutplan.application.schedule.PreviewResult;
import com.bank.cutplan.application.schedule.RescheduleService;
import com.bank.cutplan.application.schedule.SeedChange;
import com.bank.cutplan.application.schedule.UndoService;
import com.bank.cutplan.schedule.domain.model.ScheduleMetrics;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 排程接口的「种子三种形态」与「无操作人」分支。
 *
 * <p>三种种子对应三种用户意图，映射错了不会报错，只会算错：
 * 给时间 = 拖拽后的新时间；给工期 = 只改时长；什么都不给 = 该任务的改动已保存、只算级联。
 */
@DisplayName("ScheduleController · 种子形态与操作人")
class ScheduleControllerSeedTest {

    private RescheduleService rescheduleService;
    private UndoService undoService;
    private PlanEventBus bus;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        rescheduleService = mock(RescheduleService.class);
        undoService = mock(UndoService.class);
        bus = new PlanEventBus();
        MappingJackson2HttpMessageConverter converter = new MappingJackson2HttpMessageConverter(
            JsonMapper.builder().addModule(new JavaTimeModule()).build());
        mockMvc = MockMvcBuilders
            .standaloneSetup(new ScheduleController(rescheduleService, undoService, bus))
            .setMessageConverters(converter)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("只给工期：映射成 withDuration，不是「只算级联」")
    void durationSeedMapsToWithDuration() throws Exception {
        when(rescheduleService.preview(eq(1L), anyList(), any(), eq(9L)))
            .thenReturn(emptyPreview());

        mockMvc.perform(post("/api/v1/plans/1/reschedule/preview")
                .header("X-User-Id", "9")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"seeds\":[{\"taskPk\":88245,\"durationMinutes\":120}]}"))
            .andExpect(status().isOk());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<SeedChange>> captor = ArgumentCaptor.forClass(List.class);
        verify(rescheduleService).preview(eq(1L), captor.capture(), any(), eq(9L));
        assertThat(captor.getValue()).hasSize(1);
        assertThat(captor.getValue().get(0).durationMinutes()).isEqualTo(120);
    }

    @Test
    @DisplayName("什么都不给：映射成「只算级联」（ofTask），不是当成零工期")
    void bareSeedMapsToOfTask() throws Exception {
        when(rescheduleService.preview(eq(1L), anyList(), any(), isNull()))
            .thenReturn(emptyPreview());

        mockMvc.perform(post("/api/v1/plans/1/reschedule/preview")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"seeds\":[{\"taskPk\":88245}]}"))
            .andExpect(status().isOk());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<SeedChange>> captor = ArgumentCaptor.forClass(List.class);
        verify(rescheduleService).preview(eq(1L), captor.capture(), any(), isNull());
        assertThat(captor.getValue().get(0).taskPk()).isEqualTo(88245L);
        assertThat(captor.getValue().get(0).planStart()).isNull();
        assertThat(captor.getValue().get(0).durationMinutes()).isNull();
    }

    @Test
    @DisplayName("成因缺省：按人工编辑（MANUAL），不是 null 传到应用层")
    void causeDefaultsToManual() throws Exception {
        when(rescheduleService.preview(eq(1L), anyList(), any(), eq(9L)))
            .thenReturn(emptyPreview());

        mockMvc.perform(post("/api/v1/plans/1/reschedule/preview")
                .header("X-User-Id", "9")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"seeds\":[{\"taskPk\":1}]}"))
            .andExpect(status().isOk());

        verify(rescheduleService).preview(eq(1L), anyList(), eq(ChangeCause.MANUAL), eq(9L));
    }

    @Test
    @DisplayName("身份头不是数字：按无操作人（null）处理，仍走完整流程")
    void nonNumericUserBecomesNull() throws Exception {
        when(rescheduleService.preview(eq(1L), anyList(), any(), isNull()))
            .thenReturn(emptyPreview());

        mockMvc.perform(post("/api/v1/plans/1/reschedule/preview")
                .header("X-User-Id", "abc")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"seeds\":[{\"taskPk\":1}]}"))
            .andExpect(status().isOk());

        verify(rescheduleService).preview(eq(1L), anyList(), any(), isNull());
    }

    @Test
    @DisplayName("A-11 无身份头：广播的 operatorId 是空串而不是 null（前端直接渲染）")
    void applyBroadcastsEmptyOperatorWhenAnonymous() throws Exception {
        when(rescheduleService.apply(eq(1L), eq("pv_1"), anyBoolean(), isNull()))
            .thenReturn(new ApplyResult(31L, "人工：1 个任务", 1, 1));

        mockMvc.perform(post("/api/v1/plans/1/reschedule/apply")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"previewToken\":\"pv_1\",\"acceptConflicts\":false}"))
            .andExpect(status().isOk());

        List<PlanEvent> events = bus.resume(1L, 0).replay();
        assertThat(events).hasSize(1);
        Map<String, Object> payload = events.get(0).payload();
        assertThat(payload).containsEntry("operatorId", "").containsEntry("affectedTaskCount", 1);
        assertThat(events.get(0).type()).isEqualTo(PlanEvent.TASKS_BULK_UPDATED);
    }

    private static PreviewResult emptyPreview() {
        return new PreviewResult("pv_1", 300,
            new PreviewResult.PreviewSummary(0, 0, 0L),
            List.of(), List.of(), List.of(), ScheduleMetrics.empty());
    }
}