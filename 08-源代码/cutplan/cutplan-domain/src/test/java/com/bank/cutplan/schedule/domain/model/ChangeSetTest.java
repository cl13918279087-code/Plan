package com.bank.cutplan.schedule.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-S2-08：变更集与变更项。
 */
class ChangeSetTest {

    private static final long PLAN_ID = 1L;

    private static ScheduleResult resultWith(List<ScheduleResult.TaskShift> shifts) {
        return new ScheduleResult(shifts, List.of(), List.of(), shifts.size(), 0L, 1L);
    }

    private static TimeRange range(String startIso, String finishIso) {
        return TimeRange.of(Instant.parse(startIso), Instant.parse(finishIso));
    }

    @Test
    @DisplayName("正推结果转变更集：每个任务只产开始/完成两项（正推不改工期）")
    void fromScheduleResultExpandsItems() {
        ScheduleResult result = resultWith(List.of(
            new ScheduleResult.TaskShift(11L,
                range("2026-12-20T01:00:00Z", "2026-12-20T02:00:00Z"),
                range("2026-12-20T02:00:00Z", "2026-12-20T03:00:00Z")),
            new ScheduleResult.TaskShift(12L, null,
                range("2026-12-20T03:00:00Z", "2026-12-20T05:00:00Z"))));

        ChangeSet set = ChangeSet.fromScheduleResult(PLAN_ID, ChangeCause.CASCADE, 9L, result,
            Map.of(11L, 3, 12L, 1));

        assertThat(set.items()).hasSize(4);
        assertThat(set.itemCount()).isEqualTo(4);
        assertThat(set.affectedTaskPks()).containsExactly(11L, 12L);
        assertThat(set.cause()).isEqualTo(ChangeCause.CASCADE);
        assertThat(set.summary()).isEqualTo("CASCADE：2 个任务、4 项变更");
        // 正推只挪时间，工期字段没变，不应有工期项
        assertThat(set.items()).extracting(ChangeItem::field)
            .doesNotContain(ChangeField.DURATION_MINUTES);
    }

    @Test
    @DisplayName("首次排程的任务：before_value 为 null，撤销才能回到「没有计划时间」")
    void firstScheduleKeepsNullBefore() {
        ScheduleResult result = resultWith(List.of(new ScheduleResult.TaskShift(21L, null,
            range("2026-12-20T01:00:00Z", "2026-12-20T03:00:00Z"))));

        ChangeSet set = ChangeSet.fromScheduleResult(PLAN_ID, ChangeCause.MANUAL, 9L, result,
            Map.of(21L, 1));

        assertThat(set.items()).extracting(ChangeItem::beforeValue).containsOnlyNulls();
        assertThat(set.items()).extracting(ChangeItem::field)
            .containsExactly(ChangeField.PLAN_START, ChangeField.PLAN_FINISH);
    }

    @Test
    @DisplayName("缺少应用后版本号：直接拒绝，不能写出无法校验版本的变更集")
    void missingVersionIsRejected() {
        ScheduleResult result = resultWith(List.of(new ScheduleResult.TaskShift(31L, null,
            range("2026-12-20T01:00:00Z", "2026-12-20T02:00:00Z"))));

        assertThatThrownBy(() -> ChangeSet.fromScheduleResult(PLAN_ID, ChangeCause.MANUAL, 9L,
            result, Map.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("缺少应用后的版本号");
    }

    @Test
    @DisplayName("撤销变更集：新旧值互换、版本取撤销后的新值、成因记为 UNDO")
    void reversalSwapsValues() {
        ChangeSet original = ChangeSet.fromScheduleResult(PLAN_ID, ChangeCause.MANUAL, 9L,
            resultWith(List.of(new ScheduleResult.TaskShift(41L,
                range("2026-12-20T01:00:00Z", "2026-12-20T02:00:00Z"),
                range("2026-12-20T03:00:00Z", "2026-12-20T04:00:00Z")))), Map.of(41L, 2));
        original.restoreIdentity(100L, Instant.parse("2026-12-20T05:00:00Z"));

        ChangeSet undo = ChangeSet.reversal(original, 9L, Map.of(41L, 3));

        assertThat(undo.cause()).isEqualTo(ChangeCause.UNDO);
        assertThat(undo.reversedFrom()).isEqualTo(100L);
        assertThat(undo.items().get(0).beforeValue()).isEqualTo("2026-12-20T03:00:00Z");
        assertThat(undo.items().get(0).afterValue()).isEqualTo("2026-12-20T01:00:00Z");
        assertThat(undo.items()).extracting(ChangeItem::afterVersion).containsOnly(3);
        assertThat(undo.summary()).startsWith("撤销变更集 #100");
    }

    @Test
    @DisplayName("撤销只能做一次：重复标记抛错，避免把两次回退叠在一起")
    void undoOnlyOnce() {
        ChangeSet set = ChangeSet.record(PLAN_ID, ChangeCause.MANUAL, null, 9L, List.of());
        set.restoreIdentity(1L, Instant.now());
        set.markUndoneBy(2L);

        assertThat(set.isUndone()).isTrue();
        assertThatThrownBy(() -> set.markUndoneBy(3L))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("空变更集：允许记录（幂等应用时表示「无需改动」），itemCount 为 0")
    void emptyChangeSetIsAllowed() {
        ChangeSet set = ChangeSet.record(PLAN_ID, ChangeCause.MANUAL, null, 9L, List.of());

        assertThat(set.isEmpty()).isTrue();
        assertThat(set.itemCount()).isZero();
        assertThat(set.summary()).isEqualTo("MANUAL：0 个任务、0 项变更");
    }

    @Test
    @DisplayName("摘要超长截断到 500 字符，不因文案让整笔事务失败")
    void summaryIsTruncated() {
        ChangeSet set = ChangeSet.record(PLAN_ID, ChangeCause.MANUAL, "x".repeat(800), 9L, List.of());

        assertThat(set.summary()).hasSize(500);
    }

    @Test
    @DisplayName("按任务分组：同一任务的多项变更聚在一起，供撤销预览展示")
    void groupByTask() {
        ChangeSet set = ChangeSet.fromScheduleResult(PLAN_ID, ChangeCause.CASCADE, 9L,
            resultWith(List.of(
                new ScheduleResult.TaskShift(51L, null,
                    range("2026-12-20T01:00:00Z", "2026-12-20T02:00:00Z")),
                new ScheduleResult.TaskShift(52L, null,
                    range("2026-12-20T02:00:00Z", "2026-12-20T03:00:00Z")))),
            Map.of(51L, 1, 52L, 1));

        assertThat(set.itemsByTask()).containsOnlyKeys(51L, 52L);
        assertThat(set.itemsByTask().get(51L)).hasSize(2);
    }

    @Test
    @DisplayName("字段枚举与 DDL 取值一一对应")
    void fieldColumnMapping() {
        assertThat(ChangeField.ofColumn("plan_start")).isEqualTo(ChangeField.PLAN_START);
        assertThat(ChangeField.DURATION_MINUTES.column()).isEqualTo("duration_minutes");
        assertThatThrownBy(() -> ChangeField.ofColumn("unknown"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("工期项格式化：分钟数写入文本列，便于直接比对与回写")
    void durationItemFormatting() {
        ChangeItem item = ChangeItem.ofDuration(61L, Duration.ofMinutes(90), Duration.ofMinutes(120), 2);

        assertThat(item.beforeValue()).isEqualTo("90");
        assertThat(item.afterValue()).isEqualTo("120");
        assertThat(item.field()).isEqualTo(ChangeField.DURATION_MINUTES);
    }
}
