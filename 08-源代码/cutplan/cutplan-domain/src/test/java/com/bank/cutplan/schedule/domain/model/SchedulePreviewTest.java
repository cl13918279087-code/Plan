package com.bank.cutplan.schedule.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.schedule.domain.model.ScheduleResult.ScheduleConflict;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.ScheduleWarning;
import com.bank.cutplan.task.domain.model.ChangeCause;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 重算预览快照（T-S2-09）。
 *
 * <p>预览是「预览 → 应用」之间唯一的信息载体，落在服务端令牌里。
 * 它自己算出的三个数字是要给用户看结论的，所以每条都得单独钉住：
 * <b>受影响任务数</b>（去重，同一任务改两个字段只算一个）、
 * <b>工期净变化</b>（只算工期字段，起止时刻平移不改变总工期）、
 * <b>版本快照</b>（预览那一刻的值，不可被外部 Map 改掉）。
 */
@DisplayName("SchedulePreview")
class SchedulePreviewTest {

    private static final Instant T0 = Instant.parse("2026-12-18T10:00:00Z");

    private static PreviewItem item(long pk, ChangeField field, String before, String after) {
        return new PreviewItem(pk, String.format("%06d", pk), field, before, after);
    }

    private static SchedulePreview preview(List<PreviewItem> items) {
        return new SchedulePreview(1L, ChangeCause.CASCADE, items, List.of(), List.of(),
            Map.of(), T0);
    }

    @Test
    @DisplayName("受影响任务数按任务去重：同一任务改开始与工期只算 1 个")
    void changedTaskCountDeduplicates() {
        SchedulePreview p = preview(List.of(
            item(1L, ChangeField.PLAN_START, null, "2026-12-20T00:00:00Z"),
            item(1L, ChangeField.DURATION_MINUTES, "60", "120"),
            item(2L, ChangeField.PLAN_FINISH, null, "2026-12-21T00:00:00Z")));

        assertThat(p.changedTaskCount()).isEqualTo(2);
        assertThat(p.affectedTaskPks()).containsExactly(1L, 2L);
    }

    @Test
    @DisplayName("受影响主键保持首次出现顺序：界面上按排程顺序展示，不能按主键排")
    void affectedTaskPksKeepFirstSeenOrder() {
        SchedulePreview p = preview(List.of(
            item(9L, ChangeField.PLAN_START, null, "x"),
            item(3L, ChangeField.PLAN_START, null, "x"),
            item(9L, ChangeField.DURATION_MINUTES, "1", "2")));

        assertThat(p.affectedTaskPks()).containsExactly(9L, 3L);
    }

    @Test
    @DisplayName("没有任何变更项：受影响数为 0，工期净变化为 0（不是 NPE）")
    void emptyPreviewIsQuiet() {
        SchedulePreview p = preview(List.of());

        assertThat(p.changedTaskCount()).isZero();
        assertThat(p.affectedTaskPks()).isEmpty();
        assertThat(p.totalDurationDeltaMinutes()).isZero();
    }

    @Test
    @DisplayName("工期净变化只累加工期字段：起止时刻平移不算，否则会得出「总工期变了」的错觉")
    void durationDeltaCountsOnlyDurationField() {
        SchedulePreview p = preview(List.of(
            item(1L, ChangeField.PLAN_START, "2026-12-20T00:00:00Z", "2026-12-20T01:00:00Z"),
            item(1L, ChangeField.PLAN_FINISH, "2026-12-20T02:00:00Z", "2026-12-20T03:00:00Z"),
            item(1L, ChangeField.DURATION_MINUTES, "120", "180"),
            item(2L, ChangeField.DURATION_MINUTES, "60", "30")));

        assertThat(p.totalDurationDeltaMinutes()).isEqualTo(30);  // (180-120) + (30-60)
    }

    @Test
    @DisplayName("工期净变化可为负：压缩工期是常态化操作，符号不能取绝对值")
    void durationDeltaCanBeNegative() {
        SchedulePreview p = preview(List.of(
            item(1L, ChangeField.DURATION_MINUTES, "480", "300")));

        assertThat(p.totalDurationDeltaMinutes()).isEqualTo(-180);
    }

    @Test
    @DisplayName("工期值的容错：null / 空白按 0，前后空格被裁掉（text 列老数据就是这种形态）")
    void durationParsingToleratesDirtyText() {
        SchedulePreview p = preview(List.of(
            item(1L, ChangeField.DURATION_MINUTES, null, " 90 "),
            item(2L, ChangeField.DURATION_MINUTES, "   ", ""),
            item(3L, ChangeField.DURATION_MINUTES, "45", null)));

        assertThat(p.totalDurationDeltaMinutes()).isEqualTo(45);  // +90 - 45
    }

    @Test
    @DisplayName("版本快照被拷贝：外部 Map 之后改动不影响预览（否则应用阶段会拿错版本号放行）")
    void baseVersionsAreCopied() {
        Map<Long, Integer> versions = new HashMap<>(Map.of(1L, 3));
        SchedulePreview p = new SchedulePreview(1L, ChangeCause.MANUAL, List.of(),
            List.of(), List.of(), versions, T0);

        versions.put(2L, 0);

        assertThat(p.baseVersions()).containsExactly(Map.entry(1L, 3));
    }

    @Test
    @DisplayName("集合字段不可就地修改：预览是不可变快照，应用阶段只读")
    void collectionsAreImmutable() {
        SchedulePreview p = preview(List.of(item(1L, ChangeField.PLAN_START, null, "x")));

        assertThatThrownBy(() -> p.items().add(item(2L, ChangeField.PLAN_START, null, "y")))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> p.conflicts().add(null))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> p.baseVersions().put(9L, 1))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("创建时间缺省用当前时刻：预览落令牌时忘了传时间也不至于建出 1970 年的记录")
    void createdAtDefaultsToNow() {
        SchedulePreview p = new SchedulePreview(1L, ChangeCause.MANUAL, List.of(),
            List.of(), List.of(), Map.of(), null);

        assertThat(p.createdAt()).isNotNull();
        assertThat(p.createdAt()).isAfter(Instant.parse("2020-01-01T00:00:00Z"));
    }

    @Test
    @DisplayName("planId 与 cause 必填：缺了就没法定位计划、没法回填审计成因")
    void planIdAndCauseAreRequired() {
        assertThatThrownBy(() -> new SchedulePreview(null, ChangeCause.MANUAL,
            List.of(), List.of(), List.of(), Map.of(), T0))
            .isInstanceOf(NullPointerException.class).hasMessageContaining("planId");
        assertThatThrownBy(() -> new SchedulePreview(1L, null,
            List.of(), List.of(), List.of(), Map.of(), T0))
            .isInstanceOf(NullPointerException.class).hasMessageContaining("cause");
    }

    @Test
    @DisplayName("冲突与警告原样保留：预览要把「算得出来但不能自动改」的情况带给用户")
    void conflictsAndWarningsAreCarried() {
        ScheduleConflict conflict = new ScheduleConflict(5L,
            ScheduleResult.ConflictType.CONSTRAINT_BROKEN, "锁定节点被上游挤掉");
        ScheduleWarning warning = new ScheduleWarning(6L, "OVER_CALENDAR", "跨非工作日");

        SchedulePreview p = new SchedulePreview(1L, ChangeCause.CASCADE,
            List.of(item(5L, ChangeField.PLAN_START, null, "x")),
            List.of(conflict), List.of(warning), Map.of(), T0);

        assertThat(p.conflicts()).containsExactly(conflict);
        assertThat(p.warnings()).containsExactly(warning);
        assertThat(p.changedTaskCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("null 集合按编程错误暴露（NPE）：预览由计算器构造，集合恒非空，静默兜空会掩盖漏填")
    void nullCollectionsAreProgrammingErrors() {
        assertThatThrownBy(() -> new SchedulePreview(1L, ChangeCause.MANUAL, null,
            List.of(), List.of(), Map.of(), T0))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new SchedulePreview(1L, ChangeCause.MANUAL, List.of(),
            List.of(), List.of(), null, T0))
            .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("ArrayList 入参也被拷贝：调用方随后追加不影响快照")
    void itemsAreCopied() {
        List<PreviewItem> items = new ArrayList<>();
        items.add(item(1L, ChangeField.PLAN_START, null, "x"));
        SchedulePreview p = new SchedulePreview(1L, ChangeCause.MANUAL, items,
            List.of(), List.of(), Map.of(), T0);

        items.add(item(2L, ChangeField.PLAN_START, null, "y"));

        assertThat(p.items()).hasSize(1);
    }
}
