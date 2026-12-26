package com.bank.cutplan.task.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 时间来源标记（需求 V2.0 §4.26，切片 S-13）。 */
@DisplayName("任务时间来源标记")
class TaskTimeSourceTest {

    private static Task newTask() {
        return Task.create(1L, TaskId.of("000100"), "人工改时间", null, WbsCode.root(1), 1);
    }

    @Test
    @DisplayName("新建任务默认 SCHEDULED 且无留痕")
    void defaultIsScheduledWithoutTrace() {
        Task t = newTask();
        assertThat(t.timeSource()).isEqualTo(TimeSource.SCHEDULED);
        assertThat(t.timeSourceBy()).isNull();
        assertThat(t.timeSourceAt()).isNull();
    }

    @Test
    @DisplayName("手工指定时间：记 MANUAL + 操作人 + 时间戳，且不得打开 timeLocked")
    void markManualKeepsUnlocked() {
        Task t = newTask();
        t.markManualTime(88L);

        assertThat(t.timeSource()).isEqualTo(TimeSource.MANUAL);
        assertThat(t.timeSourceBy()).isEqualTo(88L);
        // 时间戳走 ClockSupport（可被测试注入固定时钟），只断言非空不比墙上时钟
        assertThat(t.timeSourceAt()).isNotNull();
        // 人工是「以此为准」不是「不许动」：打开锁定会让工期变更不再反映到完成时间
        assertThat(t.isTimeLocked()).as("人工改时间不得退化成 timeLocked").isFalse();
    }

    @Test
    @DisplayName("操作人不合法（0 或负数）直接拒绝，不落「0 号操作人」")
    void rejectsNonPositiveOperator() {
        Task t = newTask();
        assertThatThrownBy(() -> t.markManualTime(0L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10001);
        assertThatThrownBy(() -> t.markManualTime(-1L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10001);
        assertThat(t.timeSource()).isEqualTo(TimeSource.SCHEDULED);
    }

    @Test
    @DisplayName("内部调用无操作人时允许：留痕只记真名，操作人留空")
    void allowsNullOperator() {
        Task t = newTask();
        t.markManualTime(null);
        assertThat(t.timeSource()).isEqualTo(TimeSource.MANUAL);
        assertThat(t.timeSourceBy()).isNull();
        assertThat(t.timeSourceAt()).isNotNull();
    }

    @Test
    @DisplayName("退回推算来源时清空留痕；已是 SCHEDULED 时重复调用无副作用")
    void markScheduledClearsTrace() {
        Task t = newTask();
        t.markManualTime(88L);
        t.markScheduledTime();
        assertThat(t.timeSource()).isEqualTo(TimeSource.SCHEDULED);
        assertThat(t.timeSourceBy()).isNull();
        assertThat(t.timeSourceAt()).isNull();

        Task fresh = newTask();
        fresh.markScheduledTime();
        assertThat(fresh.timeSource()).isEqualTo(TimeSource.SCHEDULED);
        assertThat(fresh.timeSourceBy()).isNull();
    }

    @Test
    @DisplayName("脱离副本带上来源标记：试算不得把人工来源丢掉")
    void copyKeepsSource() {
        Task t = newTask();
        t.markManualTime(88L);
        Task c = t.copy();
        assertThat(c.timeSource()).isEqualTo(TimeSource.MANUAL);
        assertThat(c.timeSourceBy()).isEqualTo(88L);
        assertThat(c.timeSourceAt()).isEqualTo(t.timeSourceAt());
    }

    @Test
    @DisplayName("快照还原：null 来源退回 SCHEDULED（历史脏数据不炸），人工留痕原样带回")
    void restoreHandlesNullAndManual() {
        TaskSnapshot nullSource = new TaskSnapshot(1L, TaskId.of("000101"), 1L, null,
            WbsCode.root(1), 1, false, "历史行", null, null, null, null, null, null,
            false, false, ConstraintType.ASAP, null, null, null, null,
            TaskStatus.NOT_STARTED, 0, null, List.of(), 0, null, null, null, null, true);
        assertThat(Task.restore(nullSource).timeSource()).isEqualTo(TimeSource.SCHEDULED);

        Instant at = Instant.parse("2026-12-26T12:00:00Z");
        TaskSnapshot manual = new TaskSnapshot(2L, TaskId.of("000102"), 1L, null,
            WbsCode.root(2), 2, false, "人工行", null, null, null, null, null, null,
            false, false, ConstraintType.MSO, null, TimeSource.MANUAL, 77L,
            at, TaskStatus.NOT_STARTED, 0, null, List.of(), 0, null, null, null, null, true);
        Task restored = Task.restore(manual);
        assertThat(restored.timeSource()).isEqualTo(TimeSource.MANUAL);
        assertThat(restored.timeSourceBy()).isEqualTo(77L);
        assertThat(restored.timeSourceAt()).isEqualTo(at);
    }
}
