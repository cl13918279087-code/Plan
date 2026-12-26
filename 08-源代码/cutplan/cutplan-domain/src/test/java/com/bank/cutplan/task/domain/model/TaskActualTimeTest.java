package com.bank.cutplan.task.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 实际开始/完成（需求 V2.0 §4.14.2，切片 S-15a）。 */
@DisplayName("任务实际时间")
class TaskActualTimeTest {

    private static final Instant T0 = Instant.parse("2026-12-26T01:00:00Z");
    private static final Instant T1 = Instant.parse("2026-12-26T02:30:00Z");

    private static Task newTask() {
        return Task.create(1L, TaskId.of("000200"), "实际时间", null, WbsCode.root(1), 1);
    }

    @Test
    @DisplayName("点开始：状态推到进行中、进度至少 1%，不编造实际完成")
    void startPushesStatusAndProgress() {
        Task t = newTask();
        assertThat(t.status()).isEqualTo(TaskStatus.NOT_STARTED);
        t.recordActualStart(T0);

        assertThat(t.actualStart()).isEqualTo(T0);
        assertThat(t.actualFinish()).isNull();
        assertThat(t.status()).isEqualTo(TaskStatus.IN_PROGRESS);
        // 只改状态不改进度会留下「进行中但 0%」，与 §4.14.3 自相矛盾
        assertThat(t.progress()).isEqualTo(1);
    }

    @Test
    @DisplayName("点完成：状态已完成 + 进度 100%；已有进度不被 1% 规则压低")
    void finishPushesDoneAndKeepsLargerProgress() {
        Task t = newTask();
        t.recordActualStart(T0);
        t.changeStatus(TaskStatus.IN_PROGRESS, 40);
        t.recordActualFinish(T1);

        assertThat(t.actualFinish()).isEqualTo(T1);
        assertThat(t.status()).isEqualTo(TaskStatus.DONE);
        assertThat(t.progress()).isEqualTo(100);
    }

    @Test
    @DisplayName("未点开始直接点完成：实际开始留空，不拿完成时间编起点")
    void finishWithoutStartLeavesStartNull() {
        Task t = newTask();
        t.recordActualFinish(T1);

        assertThat(t.actualStart()).isNull();
        assertThat(t.actualFinish()).isEqualTo(T1);
        assertThat(t.status()).isEqualTo(TaskStatus.DONE);
    }

    @Test
    @DisplayName("实际完成早于实际开始：拒绝且不改任何字段")
    void finishBeforeStartIsRejected() {
        Task t = newTask();
        t.recordActualStart(T1);
        assertThatThrownBy(() -> t.recordActualFinish(T0))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30228);
        assertThat(t.actualFinish()).isNull();
        assertThat(t.status()).isEqualTo(TaskStatus.IN_PROGRESS);
    }

    @Test
    @DisplayName("已完成任务再打点走修正入口：E30229")
    void repunchOnDoneIsRejected() {
        Task t = newTask();
        t.recordActualFinish(T1);
        assertThatThrownBy(() -> t.recordActualStart(T0))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30229);
        assertThatThrownBy(() -> t.recordActualFinish(T1))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30229);
        assertThat(t.actualFinish()).isEqualTo(T1);
    }

    @Test
    @DisplayName("过滤：已取消任务不能记实际完成；汇总任务实际时间只读")
    void cancelledAndSummaryAreRejected() {
        Task cancelled = newTask();
        cancelled.changeStatus(TaskStatus.CANCELLED, 0);
        assertThatThrownBy(() -> cancelled.recordActualFinish(T1))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10001);
        assertThat(cancelled.actualFinish()).isNull();

        Task summary = newTask();
        summary.markSummary(true);
        assertThatThrownBy(() -> summary.recordActualStart(T0))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30204);
        assertThatThrownBy(() -> summary.correctActual(T0, T1, "汇总任务不可改"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30204);
    }

    @Test
    @DisplayName("人工修正：原因必填、顺序校验、可清空，且不动状态（修的是时间不是进度）")
    void correctionRequiresReasonAndKeepsStatus() {
        Task t = newTask();
        t.recordActualStart(T1);
        t.changeStatus(TaskStatus.IN_PROGRESS, 30);

        assertThatThrownBy(() -> t.correctActual(T0, T1, "  "))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30227);
        assertThatThrownBy(() -> t.correctActual(T1, T0, "记反了"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30228);
        assertThat(t.actualStart()).as("被拒的修正不得留下半截写入").isEqualTo(T1);

        t.correctActual(T0, null, "开始时间录错了");
        assertThat(t.actualStart()).isEqualTo(T0);
        assertThat(t.actualFinish()).isNull();
        assertThat(t.status()).as("修正时间不改状态机").isEqualTo(TaskStatus.IN_PROGRESS);
        assertThat(t.progress()).isEqualTo(30);
    }

    @Test
    @DisplayName("试算副本带实际时间与截止日期（原 copy 漏拷 deadline）")
    void copyCarriesActualTimes() {
        Task t = newTask();
        t.recordActualStart(T0);
        t.recordActualFinish(T1);
        t.changeDeadline(T1);

        Task c = t.copy();
        assertThat(c.actualStart()).isEqualTo(T0);
        assertThat(c.actualFinish()).isEqualTo(T1);
        assertThat(c.deadline()).isEqualTo(T1);
    }
}
