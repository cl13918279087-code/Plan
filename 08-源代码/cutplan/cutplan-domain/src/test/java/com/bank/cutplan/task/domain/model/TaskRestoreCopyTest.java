package com.bank.cutplan.task.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ClockSupport;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Task 的还原、复制与属性变更（T-S2 系列，补 TaskTest 之外的分支）。
 *
 * <p>两类风险值得单独盯：
 * <ul>
 *   <li><b>{@link Task#restore} 的默认值</b>：库里的历史行可能 `duration`、`status`、
 *       `executor_ids` 是 null。还原时若不兜默认值，重算和导出会在第一批老数据上炸，
 *       而这类数据上线半年后才会被翻出来。</li>
 *   <li><b>{@link Task#copy} 的隔离</b>：试算走副本。副本若与原对象共享可变集合，
 *       一次「预览」就能把执行人列表改脏，且脏值随下一次读取扩散到别的请求。</li>
 * </ul>
 */
class TaskRestoreCopyTest {

    private static final Instant T0 = Instant.parse("2026-12-20T00:00:00Z");

    @BeforeAll
    static void fixClock() {
        ClockSupport.install(Clock.fixed(T0, ZoneId.of("Asia/Shanghai")));
    }

    private Task task;

    @BeforeEach
    void setUp() {
        task = Task.create(1L, TaskId.of("000001"), "投产割接-网络切换",
            null, WbsCode.of("1"), 1);
    }

    private static TimeRange range(int fromHour, int toHour) {
        return TimeRange.of(T0.plus(java.time.Duration.ofHours(fromHour)),
            T0.plus(java.time.Duration.ofHours(toHour)));
    }

    private static ErrorCode codeOf(Runnable r) {
        try {
            r.run();
            return null;
        } catch (BusinessException e) {
            return e.code();
        }
    }

    /** 全字段快照，便于各用例只改需要的字段。 */
    private static TaskSnapshot snapshot(java.util.function.UnaryOperator<TaskSnapshot> tweak) {
        TaskSnapshot s = new TaskSnapshot(77L, TaskId.of("000777"), 1L, 5L, WbsCode.of("1.2"), 3,
            false, "数据迁移", 11L, 22L, range(0, 2),
            Duration.of(2, DurationUnit.HOUR), DurationUnit.HOUR, 33L,
            false, true, ConstraintType.MSO, T0, TimeSource.SCHEDULED, null, null, TaskStatus.IN_PROGRESS, 40, 44L,
            List.of(44L, 45L), 6, null, null, null, null, true);
        return tweak.apply(s);
    }

    @Nested
    @DisplayName("还原（仓储专用入口）")
    class Restoring {

        @Test
        @DisplayName("全字段还原：业务代码绕过 create 拿到的实例与库里一致")
        void restoresAllFields() {
            Task restored = Task.restore(snapshot(s -> s));

            assertThat(restored.id()).isEqualTo(77L);
            assertThat(restored.taskId().value()).isEqualTo("000777");
            assertThat(restored.planId()).isEqualTo(1L);
            assertThat(restored.parentId()).isEqualTo(5L);
            assertThat(restored.wbsCode().value()).isEqualTo("1.2");
            assertThat(restored.sortNo()).isEqualTo(3);
            assertThat(restored.name()).isEqualTo("数据迁移");
            assertThat(restored.stageId()).isEqualTo(11L);
            assertThat(restored.systemId()).isEqualTo(22L);
            assertThat(restored.planTime()).isEqualTo(range(0, 2));
            assertThat(restored.duration().minutes()).isEqualTo(120);
            assertThat(restored.durationUnit()).isEqualTo(DurationUnit.HOUR);
            assertThat(restored.calendarId()).isEqualTo(33L);
            assertThat(restored.isTimeLocked()).isTrue();
            assertThat(restored.constraintType()).isEqualTo(ConstraintType.MSO);
            assertThat(restored.constraintDate()).isEqualTo(T0);
            assertThat(restored.status()).isEqualTo(TaskStatus.IN_PROGRESS);
            assertThat(restored.progress()).isEqualTo(40);
            assertThat(restored.ownerId()).isEqualTo(44L);
            assertThat(restored.executorIds()).containsExactly(44L, 45L);
            assertThat(restored.version()).isEqualTo(6);
            assertThat(restored.isDeleted()).isFalse();
        }

        @Test
        @DisplayName("历史行缺字段：duration/constraintType/status/executorIds 为 null 时兜默认值，不抛")
        void nullColumnsFallBackToDefaults() {
            Task restored = Task.restore(snapshot(s -> new TaskSnapshot(
                s.id(), s.taskId(), s.planId(), s.parentId(), s.wbsCode(), s.sortNo(),
                s.summary(), s.name(), s.stageId(), s.systemId(), s.planTime(),
                null, null, s.calendarId(), s.milestone(), s.timeLocked(),
                null, null, TimeSource.SCHEDULED, null, null, null, 0, null, null, 0, null, null, null, null, true)));

            assertThat(restored.duration().isZero()).as("工期 null → 零工期").isTrue();
            assertThat(restored.constraintType()).isEqualTo(ConstraintType.ASAP);
            assertThat(restored.status()).isEqualTo(TaskStatus.NOT_STARTED);
            assertThat(restored.executorIds()).isEmpty();
        }

        @Test
        @DisplayName("还原不重放校验也不产生事件：库里已校验过的状态照读，历史脏数据不炸")
        void restoreDoesNotValidateOrEmit() {
            // 库里可能存着「汇总任务却有工期」「进度 40 但状态 DONE」这类组合
            Task restored = Task.restore(snapshot(s -> new TaskSnapshot(
                s.id(), s.taskId(), s.planId(), s.parentId(), s.wbsCode(), s.sortNo(),
                true, s.name(), s.stageId(), s.systemId(), s.planTime(),
                Duration.ofMinutes(90), DurationUnit.MINUTE, s.calendarId(), false,
                s.timeLocked(), s.constraintType(), s.constraintDate(), TimeSource.SCHEDULED, null, null,
                TaskStatus.DONE, 40, s.ownerId(), s.executorIds(), s.version(), null, null, null, null, true)));

            assertThat(restored.peekEvents()).isEmpty();
            assertThat(restored.progress()).isEqualTo(40);
            assertThat(restored.duration().minutes()).isEqualTo(90);
        }

        @Test
        @DisplayName("还原的快照为 null：直接 NPE 点名参数，不静默造空任务")
        void nullSnapshotIsRejected() {
            assertThatThrownBy(() -> Task.restore(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("snapshot");
        }

        @Test
        @DisplayName("执行人列表做了防御性拷贝：外部 List 之后改动不影响快照")
        void snapshotCopiesExecutorsDefensively() {
            List<Long> mutable = new ArrayList<>(List.of(1L, 2L));
            TaskSnapshot s = snapshot(x -> new TaskSnapshot(
                x.id(), x.taskId(), x.planId(), x.parentId(), x.wbsCode(), x.sortNo(),
                x.summary(), x.name(), x.stageId(), x.systemId(), x.planTime(),
                x.duration(), x.durationUnit(), x.calendarId(), x.milestone(),
                x.timeLocked(), x.constraintType(), x.constraintDate(), x.timeSource(),
                x.timeSourceBy(), x.timeSourceAt(), x.status(),
                x.progress(), x.ownerId(), mutable, x.version(), x.deletedAt(), null, null, null, true));

            mutable.add(3L);

            assertThat(s.executorIds()).containsExactly(1L, 2L);
        }
    }

    @Nested
    @DisplayName("复制（试算用副本）")
    class Copying {

        @Test
        @DisplayName("副本状态与原对象一致，且改副本不影响原对象")
        void copyIsIsolated() {
            task.changeTime(range(0, 2), ChangeCause.MANUAL, false);
            task.assignOwner(9L);
            task.setExecutors(List.of(9L, 10L));
            task.markSummary(false);

            Task copy = task.copy();
            copy.changeTime(range(0, 5), ChangeCause.MANUAL, false);
            copy.rename("副本改名");
            copy.setExecutors(List.of(99L));

            assertThat(copy.planTime()).isEqualTo(range(0, 5));
            assertThat(task.planTime()).as("原对象的时间不被试算改掉，否则撤销无从下手").isEqualTo(range(0, 2));
            assertThat(task.name()).isEqualTo("投产割接-网络切换");
            assertThat(task.executorIds()).as("执行人列表不共享").containsExactly(9L, 10L);
            assertThat(task.duration().minutes()).isEqualTo(120);
        }

        @Test
        @DisplayName("副本不带走领域事件：试算产生的事件没有订阅者，复制过去只是噪音")
        void copyDropsEvents() {
            task.changeTime(range(0, 2), ChangeCause.MANUAL, false);
            assertThat(task.peekEvents()).isNotEmpty();

            assertThat(task.copy().peekEvents()).isEmpty();
        }

        @Test
        @DisplayName("复制未持久化任务：主键与版本保持 null/0，不凭空造出身份")
        void copyOfUnsavedTaskKeepsNoIdentity() {
            Task copy = task.copy();

            assertThat(copy.id()).isNull();
            assertThat(copy.version()).isZero();
            assertThat(copy.taskId().value()).isEqualTo("000001");
        }
    }

    @Nested
    @DisplayName("属性变更与校验")
    class AttributeChanges {

        @Test
        @DisplayName("改名：首尾空格被裁掉")
        void renameTrims() {
            task.rename("  割接演练  ");
            assertThat(task.name()).isEqualTo("割接演练");
        }

        @Test
        @DisplayName("改名：空白名与超长名被拒")
        void renameValidates() {
            assertThat(codeOf(() -> task.rename("   "))).isEqualTo(ErrorCode.E10001);
            assertThat(codeOf(() -> task.rename(null))).isEqualTo(ErrorCode.E10001);
            assertThat(codeOf(() -> task.rename("割".repeat(Task.NAME_MAX_LEN + 1))))
                .isEqualTo(ErrorCode.E10001);
            assertThat(task.name()).isEqualTo("投产割接-网络切换");
        }

        @Test
        @DisplayName("责任人 / 阶段 / 系统 / 日历可改可清空（清空是合法业务动作：退回未分配）")
        void ownerStageSystemCalendarAreAssignable() {
            task.assignOwner(8L);
            task.changeStage(2L);
            task.changeSystem(3L);
            task.changeCalendar(4L);

            assertThat(task.ownerId()).isEqualTo(8L);
            assertThat(task.stageId()).isEqualTo(2L);
            assertThat(task.systemId()).isEqualTo(3L);
            assertThat(task.calendarId()).isEqualTo(4L);

            task.assignOwner(null);
            task.changeStage(null);
            task.changeSystem(null);
            task.changeCalendar(null);

            assertThat(task.ownerId()).isNull();
            assertThat(task.stageId()).isNull();
            assertThat(task.systemId()).isNull();
            assertThat(task.calendarId()).isNull();
        }

        @Test
        @DisplayName("执行人：null 当空列表；入参 List 被拷贝，外部改动不串进来")
        void executorsAreCopied() {
            List<Long> ids = new ArrayList<>(List.of(1L, 2L));
            task.setExecutors(ids);
            ids.add(3L);

            assertThat(task.executorIds()).containsExactly(1L, 2L);

            task.setExecutors(null);
            assertThat(task.executorIds()).isEmpty();
        }

        @Test
        @DisplayName("执行人只读视图：调用方不能就地改掉聚合内部列表")
        void executorsAreUnmodifiable() {
            task.setExecutors(List.of(1L));

            assertThatThrownBy(() -> task.executorIds().add(2L))
                .isInstanceOf(UnsupportedOperationException.class);
        }

        @Test
        @DisplayName("状态与进度：进度越界、已完成但进度非 100 被拒；合法组合生效")
        void statusAndProgressValidated() {
            assertThat(codeOf(() -> task.changeStatus(TaskStatus.IN_PROGRESS, -1))).isEqualTo(ErrorCode.E10001);
            assertThat(codeOf(() -> task.changeStatus(TaskStatus.IN_PROGRESS, 101))).isEqualTo(ErrorCode.E10001);
            assertThat(codeOf(() -> task.changeStatus(TaskStatus.DONE, 99))).isEqualTo(ErrorCode.E10001);
            assertThatThrownBy(() -> task.changeStatus(null, 0))
                .as("状态为 null 属编程错误，用 NPE 暴露而不是业务码")
                .isInstanceOf(NullPointerException.class);

            task.changeStatus(TaskStatus.IN_PROGRESS, 35);
            assertThat(task.status()).isEqualTo(TaskStatus.IN_PROGRESS);
            assertThat(task.progress()).isEqualTo(35);

            task.changeStatus(TaskStatus.DONE, 100);
            assertThat(task.status()).isEqualTo(TaskStatus.DONE);
        }

        @Test
        @DisplayName("里程碑：已有非零工期时不能直接改成里程碑（I-7）")
        void milestoneRequiresZeroDuration() {
            task.changeDuration(Duration.ofMinutes(30), DurationUnit.MINUTE);

            assertThat(codeOf(() -> task.markMilestone(true))).isEqualTo(ErrorCode.E30205);
            assertThat(task.isMilestone()).isFalse();

            task.markMilestone(false);
            assertThat(task.isMilestone()).isFalse();
        }

        @Test
        @DisplayName("锁定是幂等的：重复设置不产生事件、不报错")
        void lockIsIdempotent() {
            task.lockTime(true);
            task.lockTime(true);
            task.pullEvents();

            assertThat(task.isTimeLocked()).isTrue();
            assertThat(task.peekEvents()).isEmpty();

            task.lockTime(false);
            assertThat(task.isTimeLocked()).isFalse();
        }

        @Test
        @DisplayName("applySchedule：里程碑不接非零区间；相同区间不产生事件")
        void applyScheduleRules() {
            task.markMilestone(true);
            assertThat(codeOf(() -> task.applySchedule(range(0, 1), ChangeCause.MANUAL)))
                .isEqualTo(ErrorCode.E30205);

            task = Task.create(1L, TaskId.of("000002"), "普通任务", null, WbsCode.of("2"), 2);
            task.applySchedule(range(0, 1), ChangeCause.CONSTRAINT);
            task.pullEvents();
            task.applySchedule(range(0, 1), ChangeCause.CONSTRAINT);

            assertThat(task.planTime()).isEqualTo(range(0, 1));
            assertThat(task.peekEvents()).isEmpty();
        }

        @Test
        @DisplayName("软删除：标记时间但保留记录；删除后不可再编辑（E30222）")
        void softDeleteBlocksFurtherEdits() {
            task.markDeleted();

            assertThat(task.isDeleted()).isTrue();
            assertThat(task.deletedAt()).isNotNull();
            assertThat(codeOf(() -> task.ensureEditable("改工期"))).isEqualTo(ErrorCode.E30222);
        }

        @Test
        @DisplayName("汇总任务不可编辑（E30204）：试算把汇总任务当叶子改会静默算错")
        void summaryTaskIsNotEditable() {
            task.markSummary(true);

            assertThat(task.isLeaf()).isFalse();
            assertThat(codeOf(() -> task.ensureEditable("改工期"))).isEqualTo(ErrorCode.E30204);
        }

        @Test
        @DisplayName("叶子任务可编辑：ensureEditable 无异常")
        void leafTaskIsEditable() {
            task.ensureEditable("改工期");

            assertThat(task.isLeaf()).isTrue();
        }

        @Test
        @DisplayName("移动：排序号非法被拒（E30211）、WBS 为 null 直接 NPE")
        void moveValidatesArguments() {
            assertThat(codeOf(() -> task.moveTo(null, null, WbsCode.of("1"), 0)))
                .isEqualTo(ErrorCode.E30211);
            assertThatThrownBy(() -> task.moveTo(null, null, null, 1))
                .isInstanceOf(NullPointerException.class);
        }
    }
}
