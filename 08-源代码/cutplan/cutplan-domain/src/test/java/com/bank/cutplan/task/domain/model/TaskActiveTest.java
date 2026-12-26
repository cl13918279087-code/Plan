package com.bank.cutplan.task.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 非活动任务（需求 V2.0 §4.23，切片 S-16a：领域字段 + 持久化往返）。 */
@DisplayName("非活动任务")
class TaskActiveTest {

    private static Task newTask() {
        return Task.create(1L, TaskId.of("000100"), "暂缓的作业", null, WbsCode.root(1), 1);
    }

    @Test
    @DisplayName("新建任务默认活动；停用后再激活可回到活动")
    void defaultsToActiveAndTogglesBack() {
        Task t = newTask();
        assertThat(t.active()).isTrue();

        t.deactivate();
        assertThat(t.active()).isFalse();

        t.activate();
        assertThat(t.active()).isTrue();
    }

    @Test
    @DisplayName("停用/激活幂等：重复调用不改状态也不产生领域事件")
    void togglesAreIdempotentAndSilent() {
        Task t = newTask();
        t.activate();
        assertThat(t.peekEvents()).as("已是活动时再激活不应有副作用").isEmpty();

        t.deactivate();
        t.deactivate();
        assertThat(t.active()).isFalse();
        t.activate();
        t.activate();
        assertThat(t.active()).isTrue();
        assertThat(t.peekEvents()).as("活动标志不产生领域事件，审计由应用层落").isEmpty();
    }

    @Test
    @DisplayName("汇总任务不可停用（聚合行没有可停用的自有时段），且状态保持不变")
    void summaryCannotBeDeactivated() {
        Task t = newTask();
        t.markSummary(true);

        assertThatThrownBy(t::deactivate)
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30204);
        assertThat(t.active()).isTrue();
    }

    @Test
    @DisplayName("停用只翻标志：计划时间、工期、约束与版本一律不动（重算由应用层触发）")
    void deactivateTouchesNothingButFlag() {
        Task t = newTask();
        t.changeDuration(Duration.ofMinutes(120), DurationUnit.MINUTE);

        t.deactivate();

        assertThat(t.active()).isFalse();
        assertThat(t.planTime()).isNull();
        assertThat(t.duration().minutes()).isEqualTo(120);
        assertThat(t.constraintType()).isEqualTo(ConstraintType.ASAP);
        assertThat(t.timeSource()).isEqualTo(TimeSource.SCHEDULED);
    }

    @Test
    @DisplayName("副本与快照都携带 active：试算副本不丢标志，库里的 false 还原后仍是 false")
    void copyAndRestoreCarryFlag() {
        Task t = newTask();
        t.deactivate();

        assertThat(t.copy().active()).isFalse();

        TaskSnapshot snap = snapshotOf(t, false);
        assertThat(Task.restore(snap).active()).isFalse();
        assertThat(Task.restore(snapshotOf(t, true)).active()).isTrue();
    }

    private static TaskSnapshot snapshotOf(Task t, boolean active) {
        return new TaskSnapshot(null, t.taskId(), t.planId(), t.parentId(), t.wbsCode(),
            t.sortNo(), t.isSummary(), t.name(), t.stageId(), t.systemId(), t.planTime(),
            t.duration(), t.durationUnit(), t.calendarId(), t.isMilestone(), t.isTimeLocked(),
            t.constraintType(), t.constraintDate(), t.timeSource(), t.timeSourceBy(),
            t.timeSourceAt(), t.status(), t.progress(), t.ownerId(), List.of(), t.version(),
            t.deletedAt(), t.deadline(), t.actualStart(), t.actualFinish(), active);
    }
}
