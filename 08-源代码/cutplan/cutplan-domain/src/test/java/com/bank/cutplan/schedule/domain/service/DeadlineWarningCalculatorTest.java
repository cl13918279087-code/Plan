package com.bank.cutplan.schedule.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.schedule.domain.model.CriticalPathResult;
import com.bank.cutplan.schedule.domain.model.DeadlineWarning;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 截止日期三级预警（需求 V2.0 §4.24，切片 S-14b）。 */
@DisplayName("截止日期三级预警")
class DeadlineWarningCalculatorTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    /** 23:00 +08。 */
    private static final Instant T2300 = Instant.parse("2026-12-13T15:00:00Z");
    /** 23:40 +08。 */
    private static final Instant T2340 = Instant.parse("2026-12-13T15:40:00Z");

    private static Task scheduled(Instant start, Instant finish) {
        Task t = Task.create(1L, TaskId.of("000200"), "截止预警任务", null, WbsCode.root(1), 1);
        t.restoreIdentity(1L, 0);
        t.changeTime(TimeRange.of(start, finish), ChangeCause.MANUAL, true);
        return t;
    }

    private static CriticalPathResult cpWith(long floatMinutes, Instant earlyFinish) {
        Map<Long, CriticalPathResult.TaskFloat> m = new LinkedHashMap<>();
        m.put(1L, new CriticalPathResult.TaskFloat(1L, floatMinutes, floatMinutes <= 0, floatMinutes < 0,
            earlyFinish.minusSeconds(600), earlyFinish, earlyFinish.minusSeconds(600), earlyFinish));
        return new CriticalPathResult(m, List.of(1L), List.of());
    }

    @Test
    @DisplayName("超出自身截止：文案带数字（差 40 分钟）")
    void deadlineExceeded() {
        Task t = scheduled(T2300.minusSeconds(600), T2340);
        t.changeDeadline(T2300);

        List<DeadlineWarning> ws = DeadlineWarningCalculator.evaluate(t, null, null, ZONE);

        assertThat(ws).hasSize(1);
        DeadlineWarning w = ws.get(0);
        assertThat(w.level()).isEqualTo(DeadlineWarning.Level.DEADLINE_EXCEEDED);
        assertThat(w.minutes()).isEqualTo(40);
        assertThat(w.message()).isEqualTo("最早可完成 23:40，晚于截止 23:00，差 40 分钟");
    }

    @Test
    @DisplayName("最早可完成取关键路径 EF：排程时间未变但 EF 更晚时仍按 EF 判定")
    void earliestFinishPrefersCriticalPathEf() {
        Task t = scheduled(T2300.minusSeconds(600), T2300);
        t.changeDeadline(T2300);

                List<DeadlineWarning> ws = DeadlineWarningCalculator.evaluate(t, null, cpWith(30, T2340), ZONE);
        assertThat(ws).extracting(DeadlineWarning::level)
            .containsExactly(DeadlineWarning.Level.DEADLINE_EXCEEDED);
        assertThat(ws.get(0).minutes()).isEqualTo(40);
    }

    @Test
    @DisplayName("超出投产窗口：与自身截止无关，单独成级")
    void cutoverExceeded() {
        Task t = scheduled(T2300.minusSeconds(600), T2340);

        List<DeadlineWarning> ws = DeadlineWarningCalculator.evaluate(t, T2300, null, ZONE);

        assertThat(ws).hasSize(1);
        assertThat(ws.get(0).level()).isEqualTo(DeadlineWarning.Level.CUTOVER_EXCEEDED);
        assertThat(ws.get(0).minutes()).isEqualTo(40);
        assertThat(ws.get(0).message()).isEqualTo("最早可完成 23:40，晚于投产窗口 23:00，差 40 分钟");
    }

    @Test
    @DisplayName("时差耗尽：0 与负值两套文案，负值不报正数差")
    void floatExhausted() {
        Task t = scheduled(T2300.minusSeconds(600), T2300);

        List<DeadlineWarning> zero = DeadlineWarningCalculator.evaluate(t, null, cpWith(0, T2300), ZONE);
        assertThat(zero.get(0).level()).isEqualTo(DeadlineWarning.Level.FLOAT_EXHAUSTED);
        assertThat(zero.get(0).message()).isEqualTo("总时差 0 分钟，已无缓冲");
        assertThat(zero.get(0).minutes()).isZero();

        List<DeadlineWarning> negative = DeadlineWarningCalculator.evaluate(t, null, cpWith(-120, T2300), ZONE);
        assertThat(negative.get(0).message()).isEqualTo("总时差 -120 分钟，排程不可行");
        assertThat(negative.get(0).minutes()).isEqualTo(-120);
    }

    @Test
    @DisplayName("未超截止/窗口且时差充足：无预警")
    void noWarningWhenHealthy() {
        Task t = scheduled(T2300.minusSeconds(600), T2300);
        t.changeDeadline(T2340);

        assertThat(DeadlineWarningCalculator.evaluate(t, T2340, cpWith(30, T2300), ZONE)).isEmpty();
    }

    @Test
    @DisplayName("未排期任务：无 EF 也无计划完成，不产生预警（不报假 0 分钟）")
    void unscheduledTaskHasNoWarning() {
        Task t = Task.create(1L, TaskId.of("000200"), "未排期任务", null, WbsCode.root(1), 1);
        t.restoreIdentity(1L, 0);
        t.changeDeadline(T2300);

        assertThat(DeadlineWarningCalculator.evaluate(t, T2300, null, ZONE)).isEmpty();
    }
}
