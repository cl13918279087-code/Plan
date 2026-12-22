package com.bank.cutplan.schedule.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 重算结果（T-S2-05）。
 *
 * <p>{@code hasChanges()} 是「要不要落库、要不要发变更通知」的唯一判据：
 * 判宽了会每次重算都写一堆空变更（出箱积压、前端无谓刷新），
 * 判窄了会把真实推移吞掉。三个列表都做了防御性拷贝，
 * 因为结果会跨线程交给落库侧使用。
 */
@DisplayName("ScheduleResult")
class ScheduleResultTest {

    private static final Instant T1 = Instant.parse("2026-12-20T09:00:00Z");
    private static final Instant T2 = Instant.parse("2026-12-21T09:00:00Z");

    @Test
    @DisplayName("没有推移就没有变更：空变更不能触发落库与通知")
    void noShiftNoChange() {
        ScheduleResult result = new ScheduleResult(List.of(), List.of(), List.of(), 3, 1, 2);

        assertThat(result.hasChanges()).isFalse();
        assertThat(result.changes()).isEmpty();
        // 闭包大小与分段耗时仍要如实带出：没有变更不等于没有计算
        assertThat(result.closureSize()).isEqualTo(3);
        assertThat(result.closureMs()).isEqualTo(1);
        assertThat(result.forwardMs()).isEqualTo(2);
    }

    @Test
    @DisplayName("有一条推移就算有变更；首次排程的 before 为 null 也算")
    void anyShiftMeansChange() {
        ScheduleResult result = new ScheduleResult(
            List.of(new ScheduleResult.TaskShift(7L, null,
                TimeRange.of(T1, T2))),
            List.of(), List.of(), 1, 0, 5);

        assertThat(result.hasChanges()).isTrue();
        assertThat(result.changes().get(0).before()).isNull();
        assertThat(result.changes().get(0).taskPk()).isEqualTo(7L);
    }

    @Test
    @DisplayName("三个列表都防御性拷贝：结果跨线程交给落库侧，改原列表不能影响已出结果")
    void listsAreCopied() {
        List<ScheduleResult.TaskShift> changes = new java.util.ArrayList<>();
        changes.add(new ScheduleResult.TaskShift(1L, null, TimeRange.of(T1, T2)));

        ScheduleResult result = new ScheduleResult(changes, List.of(), List.of(), 1, 0, 0);
        changes.clear();

        assertThat(result.changes()).hasSize(1);
    }
}