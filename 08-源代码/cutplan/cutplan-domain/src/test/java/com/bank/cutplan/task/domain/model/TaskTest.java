package com.bank.cutplan.task.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ClockSupport;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.event.TaskDurationChangedEvent;
import com.bank.cutplan.task.domain.event.TaskMovedEvent;
import com.bank.cutplan.task.domain.event.TaskTimeChangedEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class TaskTest {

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
        return TimeRange.of(T0.plus(java.time.Duration.ofHours(fromHour)), T0.plus(java.time.Duration.ofHours(toHour)));
    }

    private static ErrorCode codeOf(Runnable r) {
        try {
            r.run();
            return null;
        } catch (BusinessException e) {
            return e.code();
        }
    }

    @Nested
    @DisplayName("创建校验")
    class Creation {

        @Test
        void 正常创建() {
            assertThat(task.name()).isEqualTo("投产割接-网络切换");
            assertThat(task.taskId().value()).isEqualTo("000001");
            assertThat(task.status()).isEqualTo(TaskStatus.NOT_STARTED);
            assertThat(task.constraintType()).isEqualTo(ConstraintType.ASAP);
            assertThat(task.duration().isZero()).isTrue();
            assertThat(task.isLeaf()).isTrue();
        }

        @Test
        void 空名称被拒() {
            assertThatThrownBy(() -> Task.create(1L, TaskId.of("000002"), "  ",
                null, WbsCode.of("1"), 1))
                .isInstanceOf(BusinessException.class);
        }

        @Test
        void 名称超长被拒() {
            String longName = "割".repeat(Task.NAME_MAX_LEN + 1);
            assertThatThrownBy(() -> Task.create(1L, TaskId.of("000003"), longName,
                null, WbsCode.of("1"), 1))
                .isInstanceOf(BusinessException.class);
        }

        @Test
        void 排序号为0被拒() {
            assertThatThrownBy(() -> Task.create(1L, TaskId.of("000004"), "x",
                null, WbsCode.of("1"), 0))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30211);
        }
    }

    @Nested
    @DisplayName("移动与 WBS")
    class Moving {

        @Test
        void 移动产生Moved事件且不含时间事件() {
            task.moveTo(9L, 1L, WbsCode.of("1.1"), 1);
            assertThat(task.parentId()).isEqualTo(9L);
            assertThat(task.wbsCode().value()).isEqualTo("1.1");
            assertThat(task.peekEvents()).hasSize(1);
            assertThat(task.peekEvents().get(0)).isInstanceOf(TaskMovedEvent.class);
        }

        @Test
        void 超过八层被拒() {
            assertThatThrownBy(() -> task.moveTo(9L, 1L, WbsCode.of("1.1.1.1.1.1.1.1.1"), 1))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30202);
        }

        @Test
        void 跨计划挂载被拒() {
            // I-3：父任务在另一个计划（planId=2）下，应拒
            assertThat(codeOf(() -> task.moveTo(9L, 2L, WbsCode.of("1.1"), 1)))
                .isEqualTo(ErrorCode.E30201);
            assertThat(task.parentId()).isNull();
        }

        @Test
        void 重排不产生用户事件() {
            task.renumber(WbsCode.of("2"), 2);
            assertThat(task.wbsCode().value()).isEqualTo("2");
            assertThat(task.peekEvents()).isEmpty();
        }
    }

    @Nested
    @DisplayName("时间变更")
    class TimeChanging {

        @Test
        void 改时间同时同步工期并产生事件() {
            task.changeTime(range(0, 3), ChangeCause.MANUAL, false);
            assertThat(task.duration().minutes()).isEqualTo(180);
            assertThat(task.peekEvents()).singleElement()
                .isInstanceOf(TaskTimeChangedEvent.class);
        }

        @Test
        void 相同区间不产生事件() {
            task.changeTime(range(0, 3), ChangeCause.MANUAL, false);
            task.pullEvents();
            task.changeTime(range(0, 3), ChangeCause.MANUAL, false);
            assertThat(task.peekEvents()).isEmpty();
        }

        @Test
        void 完工任务改时间需确认() {
            task.changeStatus(TaskStatus.DONE, 100);
            assertThat(codeOf(() -> task.changeTime(range(0, 2), ChangeCause.MANUAL, false)))
                .isEqualTo(ErrorCode.E30208);
            task.changeTime(range(0, 2), ChangeCause.MANUAL, true);
            assertThat(task.planTime()).isEqualTo(range(0, 2));
        }

        @Test
        void 里程碑不允许非零区间() {
            task.markMilestone(true);
            assertThat(codeOf(() -> task.changeTime(range(0, 1), ChangeCause.MANUAL, false)))
                .isEqualTo(ErrorCode.E30205);
        }

        @Test
        void 锁定时间不产生事件也不改时间() {
            task.lockTime(true);
            assertThat(task.isTimeLocked()).isTrue();
            assertThat(task.planTime()).isNull();
        }
    }

    @Nested
    @DisplayName("工期变更")
    class DurationChanging {

        @Test
        void 改工期产生事件() {
            task.changeDuration(Duration.of(2, DurationUnit.HOUR), DurationUnit.HOUR);
            assertThat(task.duration().minutes()).isEqualTo(120);
            assertThat(task.peekEvents()).singleElement()
                .isInstanceOf(TaskDurationChangedEvent.class);
        }

        @Test
        void 汇总任务不可直改工期() {
            task.markSummary(true);
            assertThat(codeOf(() ->
                task.changeDuration(Duration.ofMinutes(60), DurationUnit.MINUTE)))
                .isEqualTo(ErrorCode.E30204);
        }

        @Test
        void 汇总任务不可直改进度() {
            task.markSummary(true);
            assertThat(codeOf(() ->
                task.changeStatus(TaskStatus.IN_PROGRESS, 50)))
                .isEqualTo(ErrorCode.E30204);
            assertThat(task.progress()).isEqualTo(0);
        }

        @Test
        void 里程碑工期必须是零() {
            task.markMilestone(true);
            assertThat(codeOf(() ->
                task.changeDuration(Duration.ofMinutes(60), DurationUnit.MINUTE)))
                .isEqualTo(ErrorCode.E30205);
        }

        @Test
        void 相同工期不产生事件() {
            task.changeDuration(Duration.ofMinutes(60), DurationUnit.MINUTE);
            task.pullEvents();
            task.changeDuration(Duration.ofMinutes(60), DurationUnit.MINUTE);
            assertThat(task.peekEvents()).isEmpty();
        }
    }

    @Nested
    @DisplayName("约束与状态")
    class ConstraintAndStatus {

        @Test
        void 约束必须配套日期() {
            assertThat(codeOf(() -> task.changeConstraint(ConstraintType.SNET, null)))
                .isEqualTo(ErrorCode.E10001);
            task.changeConstraint(ConstraintType.SNET, T0);
            assertThat(task.constraintType()).isEqualTo(ConstraintType.SNET);
        }

        @Test
        void ASAP不许多余日期() {
            assertThat(codeOf(() -> task.changeConstraint(ConstraintType.ASAP, T0)))
                .isEqualTo(ErrorCode.E10001);
        }

        @Test
        void 进度越界被拒() {
            assertThat(codeOf(() -> task.changeStatus(TaskStatus.IN_PROGRESS, 101)))
                .isEqualTo(ErrorCode.E10001);
            assertThat(codeOf(() -> task.changeStatus(TaskStatus.IN_PROGRESS, -1)))
                .isEqualTo(ErrorCode.E10001);
        }

        @Test
        void 完成状态进度必须满() {
            assertThat(codeOf(() -> task.changeStatus(TaskStatus.DONE, 90)))
                .isEqualTo(ErrorCode.E10001);
            task.changeStatus(TaskStatus.DONE, 100);
            assertThat(task.status().isTerminal()).isTrue();
        }
    }

    @Nested
    @DisplayName("事件拉取")
    class EventPulling {

        @Test
        void 拉取后清空() {
            task.changeTime(range(0, 1), ChangeCause.MANUAL, false);
            assertThat(task.pullEvents()).hasSize(1);
            assertThat(task.pullEvents()).isEmpty();
        }

        @Test
        void 事件带固定时钟() {
            task.changeTime(range(0, 1), ChangeCause.MANUAL, false);
            TaskTimeChangedEvent e = (TaskTimeChangedEvent) task.peekEvents().get(0);
            assertThat(e.occurredAt()).isEqualTo(T0);
            assertThat(e.isManual()).isTrue();
            assertThat(e.after()).isEqualTo(range(0, 1));
            assertThat(e.before()).isNull();
        }
    }

    @Nested
    @DisplayName("撤销首次排程：清空计划时间")
    class ClearSchedule {

        @Test
        @DisplayName("有排程时清空时间但保留工期（工期是用户工作量，不是排程产物）")
        void clearKeepsDuration() throws Exception {
            task.changeDuration(com.bank.cutplan.task.domain.model.Duration.ofMinutes(120),
                com.bank.cutplan.task.domain.model.DurationUnit.MINUTE);
            task.changeTime(range(0, 2), ChangeCause.MANUAL, false);
            task.pullEvents();

            task.clearSchedule();

            assertThat(task.planTime()).isNull();
            assertThat(task.duration().minutes()).as("工期被清掉就是撤销一次排程连工作量也丢了")
                .isEqualTo(120);
            assertThat(task.pullEvents()).as("清空本身不产生时间变更事件").isEmpty();
        }

        @Test
        @DisplayName("本就没有时间时重复清空是幂等的，不抛不产生事件")
        void clearIsIdempotent() {
            task.clearSchedule();
            task.clearSchedule();

            assertThat(task.planTime()).isNull();
            assertThat(task.pullEvents()).isEmpty();
        }
    }
}
