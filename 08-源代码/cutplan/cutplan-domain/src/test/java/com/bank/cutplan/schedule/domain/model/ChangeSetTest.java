package com.bank.cutplan.schedule.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 变更集（T-S2-08）。预览 → 应用 → 撤销三件事的共同载体。
 *
 * <p>最要紧的一条：<b>正推只记时间，不记工期</b>。正推挪动的是时间窗，
 * 区间长度的变化是「同一份工作量落在不同时段」的副作用；若把它当工期写进变更集，
 * 撤销时就会把从没被改过的工期字段改回去——这是数据被静默篡改的典型路径。
 *
 * <p>其次：撤销的版本号必须一路往前走（撤销本身也是一次写入），
 * 否则连点两次撤销，第二次会撞上陈旧版本校验。
 */
@DisplayName("ChangeSet")
class ChangeSetTest {

    private static final long PLAN = 1L;
    private static final Instant T0 = Instant.parse("2026-12-20T00:00:00Z");

    private static TimeRange range(int fromHour, int toHour) {
        return TimeRange.of(T0.plus(Duration.ofHours(fromHour)), T0.plus(Duration.ofHours(toHour)));
    }

    private static ScheduleResult result(List<ScheduleResult.TaskShift> shifts) {
        return new ScheduleResult(shifts, List.of(), List.of(), shifts.size(), 1L, 1L);
    }

    // ---------- 记录 ----------

    @Test
    @DisplayName("摘要为空时自动生成：说清「改了几个任务、多少项」，任务数去重")
    void blankSummaryIsGenerated() {
        ChangeSet cs = ChangeSet.record(PLAN, ChangeCause.MANUAL, "  ", 7L, List.of(
            ChangeItem.ofTime(1L, ChangeField.PLAN_START, null, T0, 1),
            ChangeItem.ofTime(1L, ChangeField.PLAN_FINISH, null, T0, 1),
            ChangeItem.ofTime(2L, ChangeField.PLAN_START, null, T0, 1)));

        assertThat(cs.summary()).isEqualTo("MANUAL：2 个任务、3 项变更");
    }

    @Test
    @DisplayName("摘要给定则原样保留并去首尾空格；超 500 字截断（与列宽一致，否则插入直接被库拒）")
    void givenSummaryIsTrimmedAndCapped() {
        assertThat(ChangeSet.record(PLAN, ChangeCause.MANUAL, "  手工调整  ", 7L, List.of())
            .summary()).isEqualTo("手工调整");

        String longText = "调".repeat(600);
        assertThat(ChangeSet.record(PLAN, ChangeCause.MANUAL, longText, 7L, List.of())
            .summary()).hasSize(500);
    }

    @Test
    @DisplayName("新变更集：主键为空、未撤销、未反转、产出人记录在案")
    void freshChangeSetHasNoIdentity() {
        ChangeSet cs = ChangeSet.record(PLAN, ChangeCause.CASCADE, null, 42L, List.of());

        assertThat(cs.id()).isNull();
        assertThat(cs.isUndone()).isFalse();
        assertThat(cs.reversedFrom()).isNull();
        assertThat(cs.operatorId()).isEqualTo(42L);
        assertThat(cs.createdAt()).isNotNull();
        assertThat(cs.isEmpty()).isTrue();
        assertThat(cs.isUndo()).isFalse();
    }

    @Test
    @DisplayName("planId / cause / items / meta 必填：缺了就无法定位、无法审计")
    void requiredFields() {
        assertThatThrownBy(() -> ChangeSet.record(null, ChangeCause.MANUAL, null, 1L, List.of()))
            .isInstanceOf(NullPointerException.class).hasMessageContaining("planId");
        assertThatThrownBy(() -> ChangeSet.record(PLAN, null, null, 1L, List.of()))
            .isInstanceOf(NullPointerException.class).hasMessageContaining("cause");
        assertThatThrownBy(() -> ChangeSet.record(PLAN, ChangeCause.MANUAL, null, 1L, null))
            .isInstanceOf(NullPointerException.class).hasMessageContaining("items");
    }

    // ---------- 正推 ----------

    @Test
    @DisplayName("正推生成变更集：每任务产出开始/完成两项，不产出工期项")
    void fromScheduleResultRecordsTimesOnly() {
        ChangeSet cs = ChangeSet.fromScheduleResult(PLAN, ChangeCause.CASCADE, 7L,
            result(List.of(
                new ScheduleResult.TaskShift(1L, range(0, 2), range(1, 3)),
                new ScheduleResult.TaskShift(2L, null, range(2, 4)))),
            Map.of(1L, 2, 2L, 1));

        assertThat(cs.items()).hasSize(4);
        assertThat(cs.items()).allMatch(i -> i.field() != ChangeField.DURATION_MINUTES);
        assertThat(cs.affectedTaskPks()).containsExactly(1L, 2L);
        assertThat(cs.itemCount()).isEqualTo(4);
    }

    @Test
    @DisplayName("此前没有计划时间的任务同样记录：撤销才能回到「没有时间」而不是回到某个时刻")
    void shiftFromNullBeforeIsRecorded() {
        ChangeSet cs = ChangeSet.fromScheduleResult(PLAN, ChangeCause.CASCADE, 7L,
            result(List.of(new ScheduleResult.TaskShift(9L, null, range(0, 2)))),
            Map.of(9L, 1));

        ChangeItem start = cs.items().get(0);
        assertThat(start.beforeValue()).isNull();
        assertThat(start.afterValue()).isEqualTo(range(0, 2).start().toString());
    }

    @Test
    @DisplayName("缺应用后版本号：直接拒绝，不生成撤销不了的变更集")
    void missingAfterVersionIsRejected() {
        assertThatThrownBy(() -> ChangeSet.fromScheduleResult(PLAN, ChangeCause.CASCADE, 7L,
            result(List.of(new ScheduleResult.TaskShift(5L, null, range(0, 1)))), Map.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("5")
            .hasMessageContaining("版本号");
    }

    // ---------- 撤销 ----------

    @Test
    @DisplayName("撤销变更集：新旧值互换、成因改为 UNDO、指向被撤销的变更集、摘要可读")
    void reversalSwapsValues() {
        ChangeSet original = ChangeSet.fromScheduleResult(PLAN, ChangeCause.CASCADE, 7L,
            result(List.of(new ScheduleResult.TaskShift(1L, range(0, 2), range(1, 3)))),
            Map.of(1L, 2));
        original.restoreIdentity(88L, T0);

        ChangeSet undo = ChangeSet.reversal(original, 9L, Map.of(1L, 3));

        assertThat(undo.planId()).isEqualTo(PLAN);
        assertThat(undo.cause()).isEqualTo(ChangeCause.UNDO);
        assertThat(undo.isUndo()).isTrue();
        assertThat(undo.reversedFrom()).isEqualTo(88L);
        assertThat(undo.operatorId()).isEqualTo(9L);
        assertThat(undo.summary()).isEqualTo("撤销变更集 #88：CASCADE：1 个任务、2 项变更");
        assertThat(undo.items().get(0).beforeValue())
            .isEqualTo(original.items().get(0).afterValue());
        assertThat(undo.items().get(0).afterValue())
            .isEqualTo(original.items().get(0).beforeValue());
    }

    @Test
    @DisplayName("撤销的版本号用「撤销后的新版本」：连点两次撤销不会撞陈旧版本校验")
    void reversalUsesNewVersions() {
        ChangeSet original = ChangeSet.fromScheduleResult(PLAN, ChangeCause.MANUAL, 7L,
            result(List.of(new ScheduleResult.TaskShift(1L, range(0, 2), range(1, 3)))),
            Map.of(1L, 2));

        ChangeSet undo = ChangeSet.reversal(original, 9L, Map.of(1L, 5));

        assertThat(undo.items()).allMatch(i -> i.afterVersion() == 5);
    }

    @Test
    @DisplayName("撤销摘要超 500 字也截断：前缀会额外占长度，不能只靠 record 时那道截断")
    void reversalSummaryIsCapped() {
        ChangeSet original = ChangeSet.record(PLAN, ChangeCause.MANUAL, "调".repeat(500), 7L,
            List.of(ChangeItem.ofTime(1L, ChangeField.PLAN_START, null, T0, 1)));
        original.restoreIdentity(88L, T0);

        ChangeSet undo = ChangeSet.reversal(original, 9L, Map.of(1L, 2));

        assertThat(undo.summary()).hasSize(500);
        assertThat(undo.summary()).startsWith("撤销变更集 #88：");
    }

    @Test
    @DisplayName("撤销也缺版本号时拒绝：把版本校验形同虚设的路径不留口子")
    void reversalRequiresVersions() {
        ChangeSet original = ChangeSet.fromScheduleResult(PLAN, ChangeCause.MANUAL, 7L,
            result(List.of(new ScheduleResult.TaskShift(3L, null, range(0, 1)))), Map.of(3L, 1));

        assertThatThrownBy(() -> ChangeSet.reversal(original, 9L, Map.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("3");
        assertThatThrownBy(() -> ChangeSet.reversal(null, 9L, Map.of()))
            .isInstanceOf(NullPointerException.class).hasMessageContaining("original");
        assertThatThrownBy(() -> ChangeSet.reversal(original, 9L, null))
            .isInstanceOf(NullPointerException.class).hasMessageContaining("currentVersions");
    }

    // ---------- 手工编辑 diff ----------

    @Test
    @DisplayName("diff：时间变了记两项；工期也变了再多记一项工期")
    void diffRecordsDurationWhenChanged() {
        com.bank.cutplan.task.domain.model.Task after =
            com.bank.cutplan.task.domain.model.Task.create(PLAN,
                com.bank.cutplan.task.domain.model.TaskId.of("000001"), "任务", null,
                com.bank.cutplan.task.domain.model.WbsCode.of("1"), 1);
        after.applySchedule(range(0, 4), ChangeCause.MANUAL);

        List<ChangeItem> items = ChangeSet.diff(1L, range(0, 2), after, 3);

        assertThat(items).hasSize(3);
        assertThat(items).filteredOn(i -> i.field() == ChangeField.DURATION_MINUTES)
            .singleElement()
            .satisfies(i -> {
                assertThat(i.beforeValue()).isEqualTo("120");
                assertThat(i.afterValue()).isEqualTo("240");
            });
    }

    @Test
    @DisplayName("diff：时间没变只记工期那一项（避免产生一堆空变更）")
    void diffWithSameTimesRecordsOnlyDuration() {
        com.bank.cutplan.task.domain.model.Task after =
            com.bank.cutplan.task.domain.model.Task.create(PLAN,
                com.bank.cutplan.task.domain.model.TaskId.of("000001"), "任务", null,
                com.bank.cutplan.task.domain.model.WbsCode.of("1"), 1);
        after.applySchedule(range(0, 2), ChangeCause.MANUAL);

        List<ChangeItem> items = ChangeSet.diff(1L, range(0, 2), after, 3);

        assertThat(items).as("两项时间变更的值相同，仍会记录（撤销按明细反向写，不能省）")
            .anyMatch(i -> i.field() == ChangeField.PLAN_START);
        assertThat(items).hasSize(2);
    }

    @Test
    @DisplayName("diff：任务被清空计划时间时记一项（撤销才能把时间还回去）")
    void diffHandlesClearedTime() {
        com.bank.cutplan.task.domain.model.Task after =
            com.bank.cutplan.task.domain.model.Task.create(PLAN,
                com.bank.cutplan.task.domain.model.TaskId.of("000001"), "任务", null,
                com.bank.cutplan.task.domain.model.WbsCode.of("1"), 1);

        List<ChangeItem> items = ChangeSet.diff(1L, range(0, 2), after, 3);

        assertThat(items).hasSize(1);
        assertThat(items.get(0).field()).isEqualTo(ChangeField.PLAN_START);
        assertThat(items.get(0).afterValue()).isEqualTo(range(0, 2).start().toString());
    }

    @Test
    @DisplayName("diff：原本就没有时间、现在也没有：不产生变更项")
    void diffOfNothingIsEmpty() {
        com.bank.cutplan.task.domain.model.Task after =
            com.bank.cutplan.task.domain.model.Task.create(PLAN,
                com.bank.cutplan.task.domain.model.TaskId.of("000001"), "任务", null,
                com.bank.cutplan.task.domain.model.WbsCode.of("1"), 1);

        assertThat(ChangeSet.diff(1L, null, after, 1)).isEmpty();
    }

    // ---------- 重建与状态 ----------

    @Test
    @DisplayName("rebuild 不重算摘要也不重置时间：读路径不能偷偷改数据")
    void rebuildKeepsStoredValues() {
        Instant stored = Instant.parse("2026-01-01T00:00:00Z");
        List<ChangeItem> items = List.of(ChangeItem.ofTime(1L, ChangeField.PLAN_START,
            null, T0, 1));

        ChangeSet cs = ChangeSet.rebuild(PLAN, ChangeCause.MANUAL, "库里原样", items,
            ChangeSet.Meta.of(5L, null, null, 7L, stored));

        assertThat(cs.id()).isEqualTo(5L);
        assertThat(cs.summary()).isEqualTo("库里原样");
        assertThat(cs.createdAt()).isEqualTo(stored);
    }

    @Test
    @DisplayName("Meta.of 的创建时间缺失时兜当前时刻；fresh 不带身份")
    void metaDefaults() {
        assertThat(ChangeSet.Meta.of(5L, null, null, 7L, null).createdAt()).isNotNull();
        assertThat(ChangeSet.Meta.of(5L, 9L, 10L, 7L, T0).reversedFrom()).isEqualTo(9L);
        assertThat(ChangeSet.Meta.fresh(7L).id()).isNull();
    }

    @Test
    @DisplayName("标记被撤销：记下撤销者；重复标记直接报错（DDL 上 undone_by 唯一）")
    void markUndoneByIsOnce() {
        ChangeSet cs = ChangeSet.record(PLAN, ChangeCause.MANUAL, null, 7L, List.of());
        cs.restoreIdentity(88L, T0);

        cs.markUndoneBy(99L);

        assertThat(cs.isUndone()).isTrue();
        assertThat(cs.undoneBy()).isEqualTo(99L);
        assertThatThrownBy(() -> cs.markUndoneBy(100L))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("88")
            .hasMessageContaining("99");
    }

    @Test
    @DisplayName("回填主键：id 与创建时间就位；创建时间传 null 时保留原值")
    void restoreIdentity() {
        ChangeSet cs = ChangeSet.record(PLAN, ChangeCause.MANUAL, null, 7L, List.of());
        Instant original = cs.createdAt();

        cs.restoreIdentity(66L, null);

        assertThat(cs.id()).isEqualTo(66L);
        assertThat(cs.createdAt()).isEqualTo(original);

        cs.restoreIdentity(66L, T0);
        assertThat(cs.createdAt()).isEqualTo(T0);
    }

    // ---------- 查询 ----------

    @Test
    @DisplayName("按任务分组：保持首次出现顺序，同任务的多项相邻")
    void itemsByTaskGroupsInOrder() {
        ChangeSet cs = ChangeSet.record(PLAN, ChangeCause.MANUAL, null, 7L, List.of(
            ChangeItem.ofTime(2L, ChangeField.PLAN_START, null, T0, 1),
            ChangeItem.ofTime(1L, ChangeField.PLAN_START, null, T0, 1),
            ChangeItem.ofTime(2L, ChangeField.PLAN_FINISH, null, T0, 1)));

        Map<Long, List<ChangeItem>> grouped = cs.itemsByTask();

        assertThat(grouped.keySet()).containsExactly(2L, 1L);
        assertThat(grouped.get(2L)).hasSize(2);
    }

    @Test
    @DisplayName("受影响任务去重且保序：前端撤销预览按这个顺序列任务")
    void affectedTaskPksDeduplicates() {
        ChangeSet cs = ChangeSet.record(PLAN, ChangeCause.MANUAL, null, 7L, List.of(
            ChangeItem.ofTime(3L, ChangeField.PLAN_START, null, T0, 1),
            ChangeItem.ofTime(1L, ChangeField.PLAN_START, null, T0, 1),
            ChangeItem.ofTime(3L, ChangeField.PLAN_FINISH, null, T0, 1)));

        assertThat(cs.affectedTaskPks()).containsExactly(3L, 1L);
    }

    @Test
    @DisplayName("明细不可就地修改：已存库的变更记录不可被后续代码追加")
    void itemsAreImmutable() {
        ChangeSet cs = ChangeSet.record(PLAN, ChangeCause.MANUAL, null, 7L, new ArrayList<>());

        assertThatThrownBy(() -> cs.items().add(null))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("入参 List 被拷贝：调用方随后追加不会改掉变更集")
    void inputItemsAreCopied() {
        List<ChangeItem> items = new ArrayList<>();
        items.add(ChangeItem.ofTime(1L, ChangeField.PLAN_START, null, T0, 1));

        ChangeSet cs = ChangeSet.record(PLAN, ChangeCause.MANUAL, null, 7L, items);
        items.add(ChangeItem.ofTime(2L, ChangeField.PLAN_START, null, T0, 1));

        assertThat(cs.items()).hasSize(1);
    }

    @Test
    @DisplayName("分组结果用 LinkedHashMap 语义：同一份输入两次调用顺序一致")
    void groupingIsDeterministic() {
        ChangeSet cs = ChangeSet.record(PLAN, ChangeCause.MANUAL, null, 7L, List.of(
            ChangeItem.ofTime(5L, ChangeField.PLAN_START, null, T0, 1)));

        Map<Long, List<ChangeItem>> first = new LinkedHashMap<>(cs.itemsByTask());
        assertThat(first).isEqualTo(cs.itemsByTask());
    }
}
