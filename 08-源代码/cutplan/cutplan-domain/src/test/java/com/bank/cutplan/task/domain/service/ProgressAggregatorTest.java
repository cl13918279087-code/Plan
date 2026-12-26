package com.bank.cutplan.task.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TaskStatus;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ProgressAggregator 单测（需求 V2.0 §4.14.1）。
 *
 * <p>验收口径：按工期加权、递归到根；「三条 1 小时 + 一条 10 小时」算术平均反例；
 * 贡献明细能回答「进度怎么来的」。
 */
class ProgressAggregatorTest {

    private static final Long PLAN = 1L;

    private InMemoryTaskRepository repo;
    private ProgressAggregator aggregator;
    private int seq = 0;

    @BeforeEach
    void setUp() {
        repo = new InMemoryTaskRepository();
        aggregator = new ProgressAggregator(repo);
    }

    private Task add(Long parentPk, String wbs, int sortNo, Integer minutes, int progress) {
        Task t = Task.create(PLAN, TaskId.ofSequence(++seq), "任务" + wbs,
            parentPk, WbsCode.of(wbs), sortNo);
        if (minutes != null && minutes > 0) {
            t.changeDuration(Duration.ofMinutes(minutes), DurationUnit.MINUTE);
        }
        if (progress > 0) {
            t.changeStatus(progress >= 100 ? TaskStatus.DONE : TaskStatus.IN_PROGRESS,
                progress);
        }
        repo.save(t);
        return t;
    }

    @Test
    @DisplayName("三层结构：改最底层进度，逐层向上反映到根")
    void 三层结构递归到根() {
        Task root = add(null, "1", 1, 360, 0);
        Task mid = add(root.id(), "1.1", 1, null, 0);
        add(mid.id(), "1.1.1", 1, 60, 100);
        add(mid.id(), "1.1.2", 2, 60, 0);
        add(root.id(), "1.2", 2, 180, 100);

        Map<Long, ProgressAggregator.ProgressRollup> result = aggregator.aggregate(PLAN);

        // 1.1 = (60*100 + 60*0) / 120 = 50
        assertThat(result.get(mid.id()).percent()).isCloseTo(50.0,
            org.assertj.core.data.Offset.offset(0.0001));
        // 根 = (120*50 + 180*100) / 300 = 80（工期是累加值而非存储值）
        assertThat(result.get(root.id()).percent()).isCloseTo(80.0,
            org.assertj.core.data.Offset.offset(0.0001));
        // 贡献明细：顶层两个直接子任务，权重为有效工期 120 / 180
        assertThat(result.get(root.id()).contributors()).hasSize(2);
        assertThat(result.get(root.id()).contributors().get(0).weightMinutes())
            .isEqualTo(120);
        assertThat(result.get(root.id()).contributors().get(0).progress())
            .isCloseTo(50.0, org.assertj.core.data.Offset.offset(0.0001));
        assertThat(result.get(root.id()).contributors().get(1).weightMinutes())
            .isEqualTo(180);
        assertThat(result.get(root.id()).totalWeightMinutes()).isEqualTo(300);
        // 叶子不出现在结果里
        assertThat(result.keySet()).containsExactlyInAnyOrder(root.id(), mid.id());
    }

    @Test
    @DisplayName("算术平均反例：三条 1 小时 100% + 一条 10 小时 0%，加权 23.08% 而非 75%")
    void 算术平均反例被拒() {
        Task root = add(null, "1", 1, null, 0);
        add(root.id(), "1.1", 1, 60, 100);
        add(root.id(), "1.2", 2, 60, 100);
        add(root.id(), "1.3", 3, 60, 100);
        add(root.id(), "1.4", 4, 600, 0);

        double percent = aggregator.aggregate(PLAN).get(root.id()).percent();

        assertThat(percent).isCloseTo(180.0 / 780 * 100,
            org.assertj.core.data.Offset.offset(0.0001));
        assertThat(percent).isCloseTo(23.0769, org.assertj.core.data.Offset.offset(0.001));
        assertThat(percent).isNotCloseTo(75.0, org.assertj.core.data.Offset.offset(1.0));
    }

    @Test
    @DisplayName("零权重退化：全是零工期里程碑时按等权平均，并可由总权重识别")
    void 零权重退化按等权() {
        Task root = add(null, "1", 1, null, 0);
        add(root.id(), "1.1", 1, 0, 100);
        add(root.id(), "1.2", 2, 0, 0);

        ProgressAggregator.ProgressRollup rollup = aggregator.aggregate(PLAN).get(root.id());

        assertThat(rollup.totalWeightMinutes()).isZero();
        assertThat(rollup.percent()).isCloseTo(50.0,
            org.assertj.core.data.Offset.offset(0.0001));
        assertThat(rollup.contributors()).extracting(c -> c.weightMinutes())
            .containsExactly(0L, 0L);
    }

    @Test
    @DisplayName("单子链：父节点直接继承唯一子节点的有效进度")
    void 单子链继承() {
        Task root = add(null, "1", 1, null, 0);
        Task mid = add(root.id(), "1.1", 1, null, 0);
        add(mid.id(), "1.1.1", 1, 60, 40);

        Map<Long, ProgressAggregator.ProgressRollup> result = aggregator.aggregate(PLAN);

        assertThat(result.get(mid.id()).percent()).isCloseTo(40.0,
            org.assertj.core.data.Offset.offset(0.0001));
        assertThat(result.get(root.id()).percent()).isCloseTo(40.0,
            org.assertj.core.data.Offset.offset(0.0001));
    }

    @Test
    @DisplayName("effectiveProgress：叶子取自身进度，汇总取派生值，不存在抛 E30207")
    void 有效进度取值() {
        Task root = add(null, "1", 1, null, 0);
        Task leaf = add(root.id(), "1.1", 1, 60, 30);

        assertThat(aggregator.effectiveProgress(PLAN, leaf.id()))
            .isCloseTo(30.0, org.assertj.core.data.Offset.offset(0.0001));
        assertThat(aggregator.effectiveProgress(PLAN, root.id()))
            .isCloseTo(30.0, org.assertj.core.data.Offset.offset(0.0001));
        assertThatThrownBy(() -> aggregator.effectiveProgress(PLAN, 404L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30207);
    }

    @Test
    @DisplayName("空工期叶子按零权重参与：不抛错，也不拉偏父节点进度")
    void 空工期叶子零权重() {
        Task root = add(null, "1", 1, null, 0);
        Task dirty = add(root.id(), "1.1", 1, null, 80);
        add(root.id(), "1.2", 2, 60, 40);

        ProgressAggregator.ProgressRollup rollup = aggregator.aggregate(PLAN).get(root.id());

        assertThat(rollup.totalWeightMinutes()).isEqualTo(60);
        assertThat(rollup.percent()).isCloseTo(40.0,
            org.assertj.core.data.Offset.offset(0.0001));
    }

    @Test
    @DisplayName("空计划返回空表；无子任务的计划不出汇总项")
    void 空计划与全叶子() {
        assertThat(aggregator.aggregate(PLAN)).isEmpty();

        add(null, "1", 1, 60, 10);

        assertThat(aggregator.aggregate(PLAN)).isEmpty();
    }
}
