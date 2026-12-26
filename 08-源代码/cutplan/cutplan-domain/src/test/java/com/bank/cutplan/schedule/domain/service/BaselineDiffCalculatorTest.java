package com.bank.cutplan.schedule.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.schedule.domain.model.BaselineDiff;
import com.bank.cutplan.schedule.domain.model.BaselineDiff.Deviation;
import com.bank.cutplan.schedule.domain.model.BaselineDiff.Kind;
import com.bank.cutplan.schedule.domain.model.BaselineDiff.TaskDeviation;
import com.bank.cutplan.schedule.domain.model.BaselineSnapshotRow;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 需求 V2.0 · 4.18.1~4.18.2：基线对比（自身偏差 vs 传导偏差、不可比、整体汇总）。
 */
class BaselineDiffCalculatorTest {

    private static final long PLAN_ID = 1L;
    private static final Instant BASE = Instant.parse("2026-12-20T00:00:00Z");

    private final BaselineDiffCalculator calculator = new BaselineDiffCalculator();

    private static Instant at(int minutes) {
        return BASE.plusSeconds(minutes * 60L);
    }

    /** 当前任务：给定主键与起止偏移（相对 BASE，分钟）。 */
    private static Task task(long pk, int startMin, int finishMin) {
        Task t = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), "T" + pk, null,
            WbsCode.root(1), 1);
        t.restoreIdentity(pk, 0);
        t.changeTime(TimeRange.of(at(startMin), at(finishMin)), ChangeCause.MANUAL, true);
        return t;
    }

    /** 当前未排期任务。 */
    private static Task unscheduled(long pk) {
        Task t = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), "T" + pk, null,
            WbsCode.root(1), 1);
        t.restoreIdentity(pk, 0);
        return t;
    }

    private static BaselineSnapshotRow row(long pk, int startMin, int finishMin) {
        return new BaselineSnapshotRow(pk, "1", "T" + pk, at(startMin), at(finishMin),
            finishMin - startMin);
    }

    private static BaselineSnapshotRow unscheduledRow(long pk) {
        return new BaselineSnapshotRow(pk, "1", "T" + pk, null, null, 60);
    }

    private static Dependency fs(long pred, long succ) {
        return Dependency.create(PLAN_ID, pred, succ, DepType.FS, 0);
    }

    private static TaskDeviation rowOf(BaselineDiff diff, long pk) {
        return diff.tasks().stream().filter(r -> r.taskPk().equals(pk)).findFirst()
            .orElseThrow();
    }

    @Test
    @DisplayName("三级链：上游自己晚 30，下游两条的 30 分钟全部算传导")
    void upstreamDelayPropagates() {
        List<BaselineSnapshotRow> snap = List.of(row(1, 0, 60), row(2, 60, 120),
            row(3, 120, 180));
        List<Task> cur = List.of(task(1, 30, 90), task(2, 90, 150), task(3, 150, 210));
        List<Dependency> deps = List.of(fs(1, 2), fs(2, 3));

        BaselineDiff diff = calculator.calculate(9L, 2, snap, cur, deps);

        assertThat(rowOf(diff, 1).deviation()).isEqualTo(new Deviation(30, 30, 0, 0, 30));
        assertThat(rowOf(diff, 2).deviation()).isEqualTo(new Deviation(30, 30, 0, 30, 0));
        assertThat(rowOf(diff, 3).deviation()).isEqualTo(new Deviation(30, 30, 0, 30, 0));
        assertThat(diff.summary().propagatedMinutes()).isEqualTo(60);
        assertThat(diff.summary().selfMinutes()).isEqualTo(30);
        assertThat(diff.summary().affectedCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("三级链中间任务自身改期 30：中间算自身，下游算传导")
    void middleTaskDelayIsSelf() {
        List<BaselineSnapshotRow> snap = List.of(row(1, 0, 60), row(2, 60, 120),
            row(3, 120, 180));
        List<Task> cur = List.of(task(1, 0, 60), task(2, 90, 150), task(3, 150, 210));
        List<Dependency> deps = List.of(fs(1, 2), fs(2, 3));

        BaselineDiff diff = calculator.calculate(9L, 2, snap, cur, deps);

        assertThat(rowOf(diff, 1).kind()).isEqualTo(Kind.COMPARABLE);
        assertThat(rowOf(diff, 1).deviation()).isEqualTo(new Deviation(0, 0, 0, 0, 0));
        assertThat(rowOf(diff, 2).deviation().selfMinutes()).isEqualTo(30);
        assertThat(rowOf(diff, 2).deviation().propagatedMinutes()).isZero();
        assertThat(rowOf(diff, 3).deviation().propagatedMinutes()).isEqualTo(30);
        assertThat(rowOf(diff, 3).deviation().selfMinutes()).isZero();
    }

    @Test
    @DisplayName("上游只晚 120、本任务只晚 30：传导不超过本任务偏差，余量不得为负")
    void propagatedNeverExceedsOwnDelay() {
        List<BaselineSnapshotRow> snap = List.of(row(1, 0, 60), row(2, 60, 120));
        List<Task> cur = List.of(task(1, 120, 180), task(2, 90, 150));
        BaselineDiff diff = calculator.calculate(9L, 1, snap, cur, List.of(fs(1, 2)));

        assertThat(rowOf(diff, 2).deviation().propagatedMinutes()).isEqualTo(30);
        assertThat(rowOf(diff, 2).deviation().selfMinutes()).isZero();
    }

    @Test
    @DisplayName("多个前置取完成偏差最大者；无依赖的任务全部算自身")
    void maxOverPredecessorsAndNoDependency() {
        List<BaselineSnapshotRow> snap = List.of(row(1, 0, 60), row(2, 0, 60), row(3, 60, 120),
            row(4, 0, 60));
        List<Task> cur = List.of(task(1, 10, 70), task(2, 40, 100), task(3, 100, 160),
            task(4, 15, 75));
        List<Dependency> deps = List.of(fs(1, 3), fs(2, 3));

        BaselineDiff diff = calculator.calculate(9L, 1, snap, cur, deps);

        assertThat(rowOf(diff, 3).deviation().propagatedMinutes()).isEqualTo(40);
        assertThat(rowOf(diff, 3).deviation().selfMinutes()).isZero();
        assertThat(rowOf(diff, 4).deviation().propagatedMinutes()).isZero();
        assertThat(rowOf(diff, 4).deviation().selfMinutes()).isEqualTo(15);
    }

    @Test
    @DisplayName("上游提前不得把人往前推：上游早 30、本任务晚 30 全算自身；提前的任务自身为负")
    void earlyUpstreamIsNotPropagated() {
        List<BaselineSnapshotRow> snap = List.of(row(1, 0, 60), row(2, 60, 120));
        List<Task> cur = List.of(task(1, -30, 30), task(2, 90, 150));

        BaselineDiff diff = calculator.calculate(9L, 1, snap, cur, List.of(fs(1, 2)));

        assertThat(rowOf(diff, 1).deviation()).isEqualTo(new Deviation(-30, -30, 0, 0, -30));
        assertThat(rowOf(diff, 2).deviation().propagatedMinutes()).isZero();
        assertThat(rowOf(diff, 2).deviation().selfMinutes()).isEqualTo(30);
        // 提前的任务不计入「受影响」，也不计入正偏差合计
        assertThat(diff.summary().affectedCount()).isEqualTo(1);
        assertThat(diff.summary().selfMinutes()).isEqualTo(30);
        assertThat(diff.summary().propagatedMinutes()).isZero();
    }

    @Test
    @DisplayName("工期变化单独报：开始未动而工期 +30，完成偏差 30、自身偏差 0 但工期偏差 30")
    void durationDeviationIsReportedSeparately() {
        List<BaselineSnapshotRow> snap = List.of(row(1, 0, 60));
        List<Task> cur = List.of(task(1, 0, 90));

        BaselineDiff diff = calculator.calculate(9L, 1, snap, cur, List.of());

        assertThat(rowOf(diff, 1).deviation()).isEqualTo(new Deviation(0, 30, 30, 0, 0));
        assertThat(diff.summary().projectFinishDeviationMinutes()).isEqualTo(30);
    }

    @Test
    @DisplayName("不可比不报 0：任一侧未排期归 UNCOMPARABLE、偏差为 null，且不进项目汇总")
    void unscheduledIsUncomparableNotNull() {
        List<BaselineSnapshotRow> snap = List.of(row(1, 0, 60), unscheduledRow(2),
            row(3, 0, 60));
        List<Task> cur = List.of(task(1, 0, 60), task(2, 0, 60), unscheduled(3));

        BaselineDiff diff = calculator.calculate(9L, 1, snap, cur, List.of());

        assertThat(rowOf(diff, 2).kind()).isEqualTo(Kind.UNCOMPARABLE);
        assertThat(rowOf(diff, 2).deviation()).isNull();
        assertThat(rowOf(diff, 2).current()).isNotNull();
        assertThat(rowOf(diff, 3).kind()).isEqualTo(Kind.UNCOMPARABLE);
        assertThat(rowOf(diff, 3).deviation()).isNull();
        assertThat(rowOf(diff, 3).current().start()).isNull();
        assertThat(diff.summary().comparableCount()).isEqualTo(1);
        assertThat(diff.summary().uncomparableCount()).isEqualTo(2);
        assertThat(diff.summary().projectFinishDeviationMinutes()).isZero();
    }

    @Test
    @DisplayName("新增与已删除单列：不进偏差行，也不改变可比计数")
    void addedAndRemovedAreCountedSeparately() {
        List<BaselineSnapshotRow> snap = List.of(row(1, 0, 60), row(2, 60, 120));
        List<Task> cur = List.of(task(1, 0, 60), task(3, 30, 90));

        BaselineDiff diff = calculator.calculate(9L, 4, snap, cur, List.of());

        assertThat(rowOf(diff, 2).kind()).isEqualTo(Kind.REMOVED);
        assertThat(rowOf(diff, 2).current()).isNull();
        assertThat(rowOf(diff, 2).deviation()).isNull();
        assertThat(rowOf(diff, 3).kind()).isEqualTo(Kind.ADDED);
        assertThat(rowOf(diff, 3).baseline()).isNull();
        assertThat(rowOf(diff, 3).deviation()).isNull();
        assertThat(diff.summary().comparableCount()).isEqualTo(1);
        assertThat(diff.summary().addedCount()).isEqualTo(1);
        assertThat(diff.summary().removedCount()).isEqualTo(1);
        assertThat(diff.summary().affectedCount()).isZero();
        assertThat(diff.baselineId()).isEqualTo(9L);
        assertThat(diff.baselineNo()).isEqualTo(4);
    }

    @Test
    @DisplayName("整体偏差取可比任务的极值：项目开始取最小、完成取最大；行序按快照序再追加新增")
    void projectSummaryUsesExtremes() {
        List<BaselineSnapshotRow> snap = new ArrayList<>(List.of(row(1, 0, 60), row(2, 100, 160)));
        List<Task> cur = new ArrayList<>(List.of(task(1, -10, 50), task(2, 160, 220),
            task(5, 0, 30)));

        BaselineDiff diff = calculator.calculate(9L, 1, snap, cur, List.of());

        assertThat(diff.summary().projectStartDeviationMinutes()).isEqualTo(-10);
        assertThat(diff.summary().projectFinishDeviationMinutes()).isEqualTo(60);
        assertThat(diff.tasks()).extracting(TaskDeviation::taskPk)
            .containsExactly(1L, 2L, 5L);
    }
}
