package com.bank.cutplan.adapter.web.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.bank.cutplan.application.plan.InstantiatedPlan;
import com.bank.cutplan.application.plan.PlanTemplateInstantiationService;
import com.bank.cutplan.application.plan.TemplatePlanCreationService;
import com.bank.cutplan.plan.domain.TemplateStructure;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/**
 * 切片 S-20b3b2b3c：整链入口的调用顺序与结果聚合。
 *
 * <p>顺序是这里最要紧的东西：先落任务树拿到 {@code ref → 主键}，再据此翻译依赖边。
 * 若把三段顺序调换，或拿 {@code windows} 当主键表传下去，编译照过、
 * 但依赖边会全部译失败（或挂到错的计划上）——故钉死顺序与入参同一性。
 */
class TemplatePlanCreationServiceTest {

    private static final TimeRange WINDOW = TimeRange.of(
        Instant.parse("2027-03-01T22:00:00Z"), Instant.parse("2027-03-02T06:00:00Z"));

    private static InstantiatedPlan created() {
        return new InstantiatedPlan(501L, 77L, "TPL-CUTOVER", 3, Map.of(), new TemplateStructure());
    }

    @Test
    @DisplayName("三段按 计划+日历 → 任务树 → 依赖成员字段 顺序调，主键表原样交给第三段")
    void runsThreeSegmentsInOrder() {
        PlanTemplateInstantiationService seg = mock(PlanTemplateInstantiationService.class);
        InstantiatedPlan created = created();
        Map<String, Long> pkByRef = new LinkedHashMap<>();
        pkByRef.put("r1", 9001L);
        pkByRef.put("r2", 9002L);
        when(seg.instantiate("TPL-CUTOVER", "P-NEW-01", "新计划", "B2027-01", WINDOW, 1001L))
            .thenReturn(created);
        when(seg.materializeTasks(created, 1001L)).thenReturn(pkByRef);

        TemplatePlanCreationService.CreationResult result =
            new TemplatePlanCreationService(seg).instantiate("TPL-CUTOVER", "P-NEW-01",
                "新计划", "B2027-01", WINDOW, 1001L);

        assertThat(result.planPk()).isEqualTo(501L);
        assertThat(result.calendarId()).isEqualTo(77L);
        assertThat(result.templateKey()).isEqualTo("TPL-CUTOVER");
        assertThat(result.templateVersion()).isEqualTo(3);
        // 任务数取落库回传的主键表条数，不是骨架里的任务数
        assertThat(result.taskCount()).isEqualTo(2);

        InOrder order = inOrder(seg);
        order.verify(seg).instantiate("TPL-CUTOVER", "P-NEW-01", "新计划", "B2027-01",
            WINDOW, 1001L);
        order.verify(seg).materializeTasks(created, 1001L);
        order.verify(seg).materializeStructure(created, pkByRef, 1001L);
        verifyNoMoreInteractions(seg);
    }

    @Test
    @DisplayName("任务树段抛错：第三段不再执行，异常原样上抛（靠外层事务整体回滚）")
    void failureInTaskSegmentSkipsStructure() {
        PlanTemplateInstantiationService seg = mock(PlanTemplateInstantiationService.class);
        InstantiatedPlan created = created();
        when(seg.instantiate(any(), any(), any(), any(), any(), anyLong())).thenReturn(created);
        when(seg.materializeTasks(created, 1001L))
            .thenThrow(new BusinessException(ErrorCode.E30102));

        assertThatThrownBy(() -> new TemplatePlanCreationService(seg).instantiate("TPL-CUTOVER",
            "P-NEW-01", "新计划", "B2027-01", WINDOW, 1001L))
            .isInstanceOf(BusinessException.class);

        verify(seg, never()).materializeStructure(any(), any(), anyLong());
    }
}