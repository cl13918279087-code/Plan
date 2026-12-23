package com.bank.cutplan.task.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * DurationAggregator 单测（T-S1-07）。
 *
 * <p>验收口径：三层结构汇总正确，汇总工期不可直改。
 */
class DurationAggregatorTest {

    private static final Long PLAN = 1L;

    private InMemoryTaskRepository repo;
    private DurationAggregator aggregator;
    private int seq = 0;

    @BeforeEach
    void setUp() {
        repo = new InMemoryTaskRepository();
        aggregator = new DurationAggregator(repo);
    }

    /** 建一个任务；minutes 为 null 表示不设工期。 */
    private Task add(Long parentPk, String wbs, int sortNo, Integer minutes) {
        Task t = Task.create(PLAN, TaskId.ofSequence(++seq), "任务" + wbs,
            parentPk, WbsCode.of(wbs), sortNo);
        if (minutes != null) {
            t.changeDuration(Duration.ofMinutes(minutes), DurationUnit.MINUTE);
        }
        repo.save(t);
        return t;
    }

    private Task add(Long parentPk, String wbs, int sortNo) {
        return add(parentPk, wbs, sortNo, null);
    }

    private void markSummary(Task t) {
        t.markSummary(true);
        repo.save(t);
    }

    @Nested
    @DisplayName("两层结构")
    class TwoLevel {

        @Test
        void 父工期等于子工期之和() {
            Task parent = add(null, "1", 1);
            add(parent.id(), "1.1", 1, 60);
            add(parent.id(), "1.2", 2, 90);

            Map<Long, Duration> result = aggregator.aggregate(PLAN);

            assertThat(result).containsOnlyKeys(parent.id());
            assertThat(result.get(parent.id()).minutes()).isEqualTo(150);
        }

        @Test
        void 叶子不出现在结果里() {
            Task parent = add(null, "1", 1);
            Task leaf = add(parent.id(), "1.1", 1, 60);

            assertThat(aggregator.aggregate(PLAN)).doesNotContainKey(leaf.id());
        }

        @Test
        void 未设工期的子任务按零计() {
            Task parent = add(null, "1", 1);
            add(parent.id(), "1.1", 1, 60);
            add(parent.id(), "1.2", 2);

            assertThat(aggregator.aggregate(PLAN).get(parent.id()).minutes()).isEqualTo(60);
        }
    }

    @Nested
    @DisplayName("三层结构")
    class ThreeLevel {

        @Test
        void 自底向上逐层累加() {
            Task root = add(null, "1", 1);
            Task mid = add(root.id(), "1.1", 1);
            add(mid.id(), "1.1.1", 1, 30);
            add(mid.id(), "1.1.2", 2, 45);
            add(root.id(), "1.2", 2, 25);

            Map<Long, Duration> result = aggregator.aggregate(PLAN);

            assertThat(result.get(mid.id()).minutes()).isEqualTo(75);
            assertThat(result.get(root.id()).minutes()).isEqualTo(100);
        }

        @Test
        void 汇总节点存量工期不参与计算() {
            Task root = add(null, "1", 1, 999);
            markSummary(root);
            Task mid = add(root.id(), "1.1", 1, 888);
            markSummary(mid);
            add(mid.id(), "1.1.1", 1, 10);

            Map<Long, Duration> result = aggregator.aggregate(PLAN);

            assertThat(result.get(mid.id()).minutes()).isEqualTo(10);
            assertThat(result.get(root.id()).minutes()).isEqualTo(10);
        }

        @Test
        void 深层链只由最深叶决定() {
            Task a = add(null, "1", 1);
            Task b = add(a.id(), "1.1", 1);
            Task c = add(b.id(), "1.1.1", 1);
            add(c.id(), "1.1.1.1", 1, 7);

            Map<Long, Duration> result = aggregator.aggregate(PLAN);

            assertThat(result.get(a.id()).minutes()).isEqualTo(7);
            assertThat(result.get(b.id()).minutes()).isEqualTo(7);
            assertThat(result.get(c.id()).minutes()).isEqualTo(7);
        }
    }

    @Nested
    @DisplayName("边界与查询接口")
    class Edges {

        @Test
        void 空计划返回空表() {
            assertThat(aggregator.aggregate(PLAN)).isEmpty();
        }

        @Test
        void 全部是叶子时结果为空表() {
            add(null, "1", 1, 10);
            add(null, "2", 2, 20);

            assertThat(aggregator.aggregate(PLAN)).isEmpty();
        }

        @Test
        void 叶子有效工期取自身() {
            Task leaf = add(null, "1", 1, 42);

            assertThat(aggregator.effectiveDuration(PLAN, leaf.id()).minutes()).isEqualTo(42);
        }

        @Test
        void 汇总节点有效工期取聚合值() {
            Task parent = add(null, "1", 1);
            add(parent.id(), "1.1", 1, 42);

            assertThat(aggregator.effectiveDuration(PLAN, parent.id()).minutes()).isEqualTo(42);
        }

        @Test
        void 不存在的任务报E30207() {
            assertThatThrownBy(() -> aggregator.effectiveDuration(PLAN, 404L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).code())
                    .isEqualTo(ErrorCode.E30207));
        }
    }

    @Nested
    @DisplayName("汇总工期不可直改")
    class NotEditable {

        @Test
        void 汇总任务改工期抛E30204() {
            Task parent = add(null, "1", 1);
            markSummary(parent);

            assertThatThrownBy(() ->
                parent.changeDuration(Duration.ofMinutes(10), DurationUnit.MINUTE))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).code())
                    .isEqualTo(ErrorCode.E30204));
        }
    }

    @Nested
    @DisplayName("规模")
    class Scale {

        @Test
        void 一千个叶子汇总正确() {
            Task parent = add(null, "1", 1);
            for (int i = 1; i <= 1000; i++) {
                add(parent.id(), "1." + i, i, 60);
            }

            assertThat(aggregator.aggregate(PLAN).get(parent.id()).minutes()).isEqualTo(60_000);
        }
    }

    @Nested
    @DisplayName("脏数据：工期列为空")
    class NullDuration {

        @Test
        @DisplayName("叶子工期为空按零参与汇总：父节点不能因此变空或整批失败")
        void nullLeafDurationCountsAsZero() {
            Task parent = add(null, "1", 1);
            Task dirty = add(parent.id(), "1.1", 1);
            Task normal = add(parent.id(), "1.2", 2, 60);

            assertThat(aggregator.aggregate(PLAN).get(parent.id()).minutes())
                .as("只有一行有工期，汇总就是那一行").isEqualTo(60);
            assertThat(aggregator.effectiveDuration(PLAN, dirty.id()).isZero())
                .as("空工期叶子对外报零，而不是 null 或抛错").isTrue();
            assertThat(aggregator.effectiveDuration(PLAN, normal.id()).minutes()).isEqualTo(60);
        }
    }
}
