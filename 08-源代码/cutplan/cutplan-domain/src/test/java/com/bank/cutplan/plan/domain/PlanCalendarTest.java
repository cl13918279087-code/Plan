package com.bank.cutplan.plan.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class PlanCalendarTest {

    private static ErrorCode codeOf(Runnable r) {
        try {
            r.run();
            return null;
        } catch (BusinessException e) {
            return e.code();
        }
    }

    @Nested
    @DisplayName("日产能口径")
    class DayMinutes {

        @Test
        void 默认全天候() {
            PlanCalendar c = PlanCalendar.continuous(1L, "默认");
            assertThat(c.dayMinutes()).isEqualTo(1440);
            assertThat(c.isWorkingDay(LocalDate.of(2026, 12, 20))).isTrue();
            assertThat(c.isWorkingDay(LocalDate.of(2026, 12, 19))).isTrue();
        }

        @Test
        void 越界被拒() {
            PlanCalendar c = PlanCalendar.continuous(1L, "默认");
            assertThat(codeOf(() -> c.changeDayMinutes(59))).isEqualTo(ErrorCode.E10001);
            assertThat(codeOf(() -> c.changeDayMinutes(1441))).isEqualTo(ErrorCode.E10001);
            c.changeDayMinutes(480);
            assertThat(c.dayMinutes()).isEqualTo(480);
        }

        @Test
        void 产能与时段矛盾时可判定() {
            PlanCalendar c = PlanCalendar.create(1L, "夜间窗口", 1440,
                List.of(1, 2, 3, 4, 5),
                List.of(WorkPeriod.of("20:00", "23:59")), List.of());
            assertThat(c.minutesPerWorkingDay()).isEqualTo(239);
            assertThat(c.isCapacityConsistent()).isTrue();
        }
    }

    @Nested
    @DisplayName("工作日与节假日")
    class WorkingDays {

        @Test
        void 周末不算工作日() {
            PlanCalendar c = PlanCalendar.create(1L, "5x8", 1440,
                List.of(1, 2, 3, 4, 5),
                List.of(WorkPeriod.of("09:00", "18:00")), List.of());
            assertThat(c.isWorkingDay(LocalDate.of(2026, 12, 18))).isTrue();   // 周五
            assertThat(c.isWorkingDay(LocalDate.of(2026, 12, 19))).isFalse();  // 周六
        }

        @Test
        void 节假日优先排除() {
            LocalDate holiday = LocalDate.of(2026, 12, 18);
            PlanCalendar c = PlanCalendar.create(1L, "5x8", 1440,
                List.of(1, 2, 3, 4, 5),
                List.of(WorkPeriod.of("09:00", "18:00")), List.of(holiday));
            assertThat(c.isWorkingDay(holiday)).isFalse();
        }

        @Test
        void 工作日为空被拒() {
            assertThat(codeOf(() -> PlanCalendar.create(1L, "x", 1440,
                List.of(), List.of(WorkPeriod.of("09:00", "18:00")), List.of())))
                .isEqualTo(ErrorCode.E10001);
        }

        @Test
        void 工作日越界被拒() {
            assertThat(codeOf(() -> PlanCalendar.create(1L, "x", 1440,
                List.of(0, 1), List.of(WorkPeriod.of("09:00", "18:00")), List.of())))
                .isEqualTo(ErrorCode.E10001);
        }
    }

    @Nested
    @DisplayName("工作时段")
    class Periods {

        @Test
        void 时段重叠被拒() {
            assertThat(codeOf(() -> PlanCalendar.create(1L, "x", 1440,
                List.of(1, 2, 3, 4, 5),
                List.of(WorkPeriod.of("20:00", "22:00"), WorkPeriod.of("21:00", "23:00")),
                List.of())))
                .isEqualTo(ErrorCode.E10001);
        }

        @Test
        void 首尾相接不算重叠() {
            PlanCalendar c = PlanCalendar.create(1L, "x", 1440,
                List.of(1, 2, 3, 4, 5),
                List.of(WorkPeriod.of("09:00", "12:00"), WorkPeriod.of("12:00", "18:00")),
                List.of());
            assertThat(c.minutesPerWorkingDay()).isEqualTo(540);
        }

        @Test
        void 时段自动排序() {
            PlanCalendar c = PlanCalendar.create(1L, "x", 1440,
                List.of(1, 2, 3, 4, 5),
                List.of(WorkPeriod.of("20:00", "22:00"), WorkPeriod.of("09:00", "12:00")),
                List.of());
            assertThat(c.workPeriods().get(0).start()).isEqualTo(LocalTime.of(9, 0));
        }

        @Test
        void 跨零点时段被拒() {
            assertThatThrownBy(() -> WorkPeriod.of("22:00", "02:00"))
                .isInstanceOf(BusinessException.class);
        }

        @Test
        void 时段为空被拒() {
            assertThat(codeOf(() -> PlanCalendar.create(1L, "x", 1440,
                List.of(1), List.of(), List.of())))
                .isEqualTo(ErrorCode.E10001);
        }
    }

    @Nested
    @DisplayName("名称与身份")
    class NameAndIdentity {

        @Test
        void 名称不能为空或空白() {
            assertThat(codeOf(() -> PlanCalendar.create(1L, null, 1440,
                List.of(1), List.of(WorkPeriod.of("09:00", "18:00")), List.of())))
                .isEqualTo(ErrorCode.E10001);
            assertThat(codeOf(() -> PlanCalendar.create(1L, "   ", 1440,
                List.of(1), List.of(WorkPeriod.of("09:00", "18:00")), List.of())))
                .isEqualTo(ErrorCode.E10001);
        }

        @Test
        void 名称不能超过一百字() {
            String tooLong = "日".repeat(101);
            assertThat(codeOf(() -> PlanCalendar.create(1L, tooLong, 1440,
                List.of(1), List.of(WorkPeriod.of("09:00", "18:00")), List.of())))
                .isEqualTo(ErrorCode.E10001);
        }

        @Test
        void 名称首尾空白被裁掉() {
            PlanCalendar c = PlanCalendar.create(1L, "  割接日历  ", 1440,
                List.of(1), List.of(WorkPeriod.of("09:00", "18:00")), List.of());

            assertThat(c.calName()).isEqualTo("割接日历");
            assertThat(c.planId()).isEqualTo(1L);
            assertThat(c.id()).isNull();
        }

        @Test
        void 改名同样受校验() {
            PlanCalendar c = PlanCalendar.create(1L, "旧名", 1440,
                List.of(1), List.of(WorkPeriod.of("09:00", "18:00")), List.of());

            c.rename("新名");
            assertThat(c.calName()).isEqualTo("新名");
            assertThat(codeOf(() -> c.rename(" "))).isEqualTo(ErrorCode.E10001);
            // 改名失败后保留原名，不能留下空名字
            assertThat(c.calName()).isEqualTo("新名");
        }
    }

    @Nested
    @DisplayName("节假日与产能一致性")
    class HolidaysAndCapacity {

        @Test
        @DisplayName("节假日传 null 归一成空列表")
        void 节假日传null归一成空列表() {
            PlanCalendar c = PlanCalendar.create(1L, "日历", 1440,
                List.of(1), List.of(WorkPeriod.of("09:00", "18:00")), null);

            assertThat(c.holidays()).isNotNull().isEmpty();
            assertThat(c.isWorkingDay(LocalDate.of(2026, 12, 21))).isTrue();
        }

        @Test
        void 时段总长不超过日折算口径即一致() {
            // 540 分钟时段 vs 1440 分钟天口径：一致（放宽时段做缓冲是允许的）
            PlanCalendar wide = PlanCalendar.create(1L, "日历", 1440,
                List.of(1), List.of(WorkPeriod.of("09:00", "18:00")), List.of());
            // 540 分钟时段 vs 480 分钟天口径：不一致，需提示
            PlanCalendar tight = PlanCalendar.create(1L, "日历", 480,
                List.of(1), List.of(WorkPeriod.of("09:00", "18:00")), List.of());

            assertThat(wide.isCapacityConsistent()).isTrue();
            assertThat(tight.isCapacityConsistent()).isFalse();
        }

        @Test
        @DisplayName("全天候日历是一天 1440 分钟且天天工作")
        void 全天候日历是一天1440分钟且天天工作() {
            PlanCalendar c = PlanCalendar.continuous(1L, "7×24");

            assertThat(c.dayMinutes()).isEqualTo(1440);
            assertThat(c.workWeek()).containsExactly(1, 2, 3, 4, 5, 6, 7);
            assertThat(c.workPeriods()).hasSize(1);
            assertThat(c.holidays()).isEmpty();
            // 周六周日也算工作日：割接窗口常跨周末
            assertThat(c.isWorkingDay(LocalDate.of(2026, 12, 26))).isTrue();
        }
    }
}
