package com.bank.cutplan.schedule.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 字段级变更项（T-S2-08）。
 *
 * <p>变更集是撤销与审计的唯一依据，两条不变式错一条就会出事故：
 * <ul>
 *   <li>{@code afterVersion} 是撤销时的比对依据——版本不对还硬回退，会覆盖别人的修改；</li>
 *   <li>字段与工厂方法要配对：`时长` 走 `ofDuration`、时刻走 `ofTime`，
 *       混用会把分钟数写进时刻列，读回来是一串无意义字符。</li>
 * </ul>
 */
@DisplayName("ChangeItem")
class ChangeItemTest {

    private static final Instant T1 = Instant.parse("2026-12-20T09:00:00Z");
    private static final Instant T2 = Instant.parse("2026-12-21T09:00:00Z");

    @Test
    @DisplayName("自定义构造：任务主键与字段必填，负版本被拒（版本是撤销的比对依据）")
    void constructorInvariants() {
        assertThatThrownBy(() -> new ChangeItem(null, null, null, ChangeField.PLAN_START,
            null, T1.toString(), 1))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ChangeItem(null, null, 1L, null, null, T1.toString(), 1))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ChangeItem(null, null, 1L, ChangeField.PLAN_START,
            null, T1.toString(), -1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("afterVersion");

        // 版本 0 合法：新建任务的首次排程就是版本 0 → 1 之前的状态
        assertThat(new ChangeItem(null, null, 1L, ChangeField.PLAN_START, null, T1.toString(), 0)
            .afterVersion()).isZero();
    }

    @Test
    @DisplayName("时刻字段：用 ofTime 落 ISO 字符串，before 为 null 表示此前没有计划时间")
    void timeItems() {
        ChangeItem fromNothing = ChangeItem.ofTime(1L, ChangeField.PLAN_START, null, T1, 3);
        assertThat(fromNothing.beforeValue()).isNull();
        assertThat(fromNothing.afterValue()).isEqualTo(T1.toString());
        assertThat(fromNothing.field()).isEqualTo(ChangeField.PLAN_START);

        ChangeItem shifted = ChangeItem.ofTime(1L, ChangeField.PLAN_FINISH, T1, T2, 4);
        assertThat(shifted.beforeValue()).isEqualTo(T1.toString());
        assertThat(shifted.afterValue()).isEqualTo(T2.toString());
    }

    @Test
    @DisplayName("时刻工厂拒接时长字段：混用会把分钟数写进时刻列，读回来是无意义字符串")
    void timeFactoryRejectsDurationField() {
        assertThatThrownBy(() -> ChangeItem.ofTime(1L, ChangeField.DURATION_MINUTES, null, T1, 1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("ofDuration");
    }

    @Test
    @DisplayName("时长字段：以分钟字符串保存，before 为 null 表示此前没有工期")
    void durationItems() {
        ChangeItem item = ChangeItem.ofDuration(1L, Duration.ofMinutes(480), Duration.ofMinutes(600), 5);

        assertThat(item.field()).isEqualTo(ChangeField.DURATION_MINUTES);
        assertThat(item.beforeValue()).isEqualTo("480");
        assertThat(item.afterValue()).isEqualTo("600");

        assertThat(ChangeItem.ofDuration(1L, null, Duration.ofMinutes(60), 0).beforeValue()).isNull();
    }

    @Test
    @DisplayName("ofShift 一次生成开始与完成两项，顺序固定；区间完全一致也生成两项（由调用方决定是否用）")
    void shiftProducesBothEndpoints() {
        TimeRange before = TimeRange.of(T1, T1.plusSeconds(3600));
        TimeRange after = TimeRange.of(T2, T2.plusSeconds(7200));

        List<ChangeItem> items = ChangeItem.ofShift(1L, before, after, 6);

        assertThat(items).extracting(ChangeItem::field)
            .containsExactly(ChangeField.PLAN_START, ChangeField.PLAN_FINISH);
        assertThat(items).extracting(ChangeItem::afterValue)
            .containsExactly(after.start().toString(), after.finish().toString());

        // 此前没有计划时间（首次排程）：before 两项都为空
        assertThat(ChangeItem.ofShift(1L, null, after, 0))
            .allMatch(i -> i.beforeValue() == null);
    }

    @Test
    @DisplayName("reversed 新旧互换、版本换成撤销后的版本：撤销包直接由它拼出来")
    void reversedSwapsValues() {
        ChangeItem original = ChangeItem.ofDuration(1L, Duration.ofMinutes(480), Duration.ofMinutes(600), 5);

        ChangeItem undo = original.reversed(6);

        assertThat(undo.beforeValue()).isEqualTo("600");
        assertThat(undo.afterValue()).isEqualTo("480");
        assertThat(undo.afterVersion()).isEqualTo(6);
        assertThat(undo.taskPk()).isEqualTo(original.taskPk());
        assertThat(undo.field()).isEqualTo(original.field());
        // 反向项不带主键与变更集：落库时由仓储分配
        assertThat(undo.id()).isNull();
        assertThat(undo.changeSetId()).isNull();
    }

    @Test
    @DisplayName("belongsTo 按任务主键判断归属：撤销时按任务过滤，不能拿 null 当通配")
    void belongsTo() {
        ChangeItem item = ChangeItem.ofTime(7L, ChangeField.PLAN_START, null, T1, 1);

        assertThat(item.belongsTo(7L)).isTrue();
        assertThat(item.belongsTo(8L)).isFalse();
        assertThat(item.belongsTo(null)).isFalse();
    }
}