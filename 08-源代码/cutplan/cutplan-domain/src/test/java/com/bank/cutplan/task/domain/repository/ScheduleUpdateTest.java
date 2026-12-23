package com.bank.cutplan.task.domain.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 重算结果的一次批量写入（T-S2-10）。
 *
 * <p>这个 record 的字段语义决定了「写不写库」：
 *
 * <ul>
 *   <li>{@code durationMinutes} 为 null 表示**工期不变**，不写该列。
 *       级联重算时绝大多数行都走这一支——若把 null 当成 0 写进去，
 *       全计划的工期会在一轮重算后集体归零；</li>
 *   <li>{@code expectedVersion} 是乐观锁凭据，批里只要一行对不上整批不写。
 *       它必须非负；负数说明调用方没从库里读到版本就构造了更新。</li>
 * </ul>
 */
@DisplayName("ScheduleUpdate")
class ScheduleUpdateTest {

    private static final Instant START = Instant.parse("2026-12-22T14:00:00Z");
    private static final Instant FINISH = Instant.parse("2026-12-22T15:30:00Z");

    @Test
    @DisplayName("正常构造：五个字段原样带回，工期为 null 表示不变")
    void constructs() {
        ScheduleUpdate update = new ScheduleUpdate(123L, START, FINISH, null, 4);

        assertThat(update.taskPk()).isEqualTo(123L);
        assertThat(update.planStart()).isEqualTo(START);
        assertThat(update.planFinish()).isEqualTo(FINISH);
        assertThat(update.durationMinutes()).isNull();
        assertThat(update.expectedVersion()).isEqualTo(4);
    }

    @Test
    @DisplayName("任务主键为空：拒——批量写入没有主键就不知道改哪一行")
    void rejectsNullTaskPk() {
        assertThatThrownBy(() -> new ScheduleUpdate(null, START, FINISH, 90, 1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("taskPk");
    }

    @Test
    @DisplayName("期望版本为负：拒——负数说明调用方没读库就构造了更新，乐观锁会形同虚设")
    void rejectsNegativeExpectedVersion() {
        assertThatThrownBy(() -> new ScheduleUpdate(123L, START, FINISH, 90, -1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("expectedVersion");
    }

    @Test
    @DisplayName("期望版本为 0 合法：新建未改过的行版本就是 0，不能误拒")
    void zeroVersionIsValid() {
        assertThat(new ScheduleUpdate(123L, START, FINISH, 90, 0).expectedVersion()).isZero();
    }

    @Test
    @DisplayName("时间可以为 null：只改工期不动时间的场景也走这条更新")
    void timesMayBeNull() {
        ScheduleUpdate durationOnly = new ScheduleUpdate(123L, null, null, 60, 2);

        assertThat(durationOnly.planStart()).isNull();
        assertThat(durationOnly.planFinish()).isNull();
        assertThat(durationOnly.durationMinutes()).isEqualTo(60);
    }

    @Test
    @DisplayName("按值判等：同内容两行相等，任一字段不同即不等（批次去重靠这个）")
    void equalityIsByValue() {
        ScheduleUpdate a = new ScheduleUpdate(123L, START, FINISH, 90, 4);
        ScheduleUpdate b = new ScheduleUpdate(123L, START, FINISH, 90, 4);

        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
        assertThat(a).isNotEqualTo(new ScheduleUpdate(123L, START, FINISH, 90, 5));
    }

    @Test
    @DisplayName("清空工厂：时间与工期全空、clearTime 为真（撤销首次排程专用）")
    void clearingCarriesNoTimes() {
        ScheduleUpdate clear = ScheduleUpdate.clearing(123L, 7);

        assertThat(clear.planStart()).isNull();
        assertThat(clear.planFinish()).isNull();
        assertThat(clear.durationMinutes()).isNull();
        assertThat(clear.clearTime()).isTrue();
        assertThat(clear.expectedVersion()).isEqualTo(7);
    }

    @Test
    @DisplayName("清空又带时间：构造即拒，不能落成「先清后写」的半截状态")
    void rejectsClearWithTimes() {
        assertThatThrownBy(() -> new ScheduleUpdate(123L, START, null, null, 3, true))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("清空计划时间");
    }
}
