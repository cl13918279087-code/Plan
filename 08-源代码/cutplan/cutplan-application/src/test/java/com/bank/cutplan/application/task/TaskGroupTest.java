package com.bank.cutplan.application.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.task.domain.query.TaskGroup;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 分组小计口径（S-06d）：加权进度算法与维度白名单。
 *
 * <p>锁两件会静默出错的事：Σ工期=0 时除零（不能抛、也不能回落成算术平均）、
 * 维度拼错必须报错（静默当「不分组」会让用户以为分组生效了）。
 */
@DisplayName("TaskGroup")
class TaskGroupTest {

    @Test
    @DisplayName("加权进度 = Σ(工期×进度)/Σ工期，四舍五入；不是条数平均")
    void weightedByDuration() {
        // 一条 300 分钟 0%，一条 100 分钟 100% → 按条数是 50，按工期是 25
        TaskGroup g = TaskGroup.of(TaskGroup.GroupBy.STAGE, "10", 2, 400, 100 * 100);

        assertThat(g.progressWeightedPct()).isEqualTo(25);
        assertThat(g.durationSumMinutes()).isEqualTo(400L);
        assertThat(g.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("加权进度四舍五入到整数")
    void roundsHalfUp() {
        // 3 个任务共 300 分钟，Σ(工期×进度)=20100 → 20100/300 = 67
        TaskGroup a = TaskGroup.of(TaskGroup.GroupBy.OWNER, "7", 3, 300, 20100);
        assertThat(a.progressWeightedPct()).isEqualTo(67);
    }

    @Test
    @DisplayName("Σ工期=0（全是里程碑）：百分比定 0，不除零也不回落算术平均")
    void zeroDuration() {
        TaskGroup g = TaskGroup.of(TaskGroup.GroupBy.STATUS, "NOT_STARTED", 3, 0, 300);

        assertThat(g.durationSumMinutes()).isZero();
        assertThat(g.progressWeightedPct())
            .as("回落成算术平均会得到 100：页面上是个看似正常的错数字").isZero();
    }

    @Test
    @DisplayName("未填键（null）保留为独立桶，不被改写成空串")
    void nullKeyKept() {
        assertThat(TaskGroup.of(TaskGroup.GroupBy.OWNER, null, 6, 0, 0).key()).isNull();
    }

    @Test
    @DisplayName("维度解析大小写不敏感；拼错抛 IllegalArgumentException（由 Web 层翻 E10001）")
    void parseGroupBy() {
        assertThat(TaskGroup.GroupBy.parse("stage")).isEqualTo(TaskGroup.GroupBy.STAGE);
        assertThat(TaskGroup.GroupBy.parse(" OWNER ")).isEqualTo(TaskGroup.GroupBy.OWNER);
        assertThatThrownBy(() -> TaskGroup.GroupBy.parse("owner_name"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TaskGroup.GroupBy.parse("stage_id"))
            .as("列名不是对外参数名").isInstanceOf(IllegalArgumentException.class);
    }
}
