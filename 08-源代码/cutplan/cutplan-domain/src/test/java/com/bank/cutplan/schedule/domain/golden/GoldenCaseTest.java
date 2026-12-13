package com.bank.cutplan.schedule.domain.golden;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.schedule.domain.model.ScheduleResult;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.ScheduleConflict;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.TaskShift;
import com.bank.cutplan.schedule.domain.service.CalendarCalculator;
import com.bank.cutplan.schedule.domain.service.ConstraintResolver;
import com.bank.cutplan.schedule.domain.service.DependencyGraph;
import com.bank.cutplan.schedule.domain.service.Scheduler;
import com.bank.cutplan.schedule.domain.service.TopoSort;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 黄金用例集（T-S2-13）。
 *
 * <p>六组用例：链式 / 菱形 / 夜间日历 / 中段锁定 / 强制开始 / 5000 基准。
 * 用例数据在 {@code src/test/resources/golden/*.json}，签的是数据文件不是代码。
 *
 * <p>这套用例的价值不在「测试覆盖率」，而在它是<b>排程规则的书面裁决</b>：
 * 每条期望值都对应一个业务口径（多前置取最晚、锁定不动、约束优先、
 * 跨日历顺延），口径变了必须先改用例数据再改实现，
 * 否则就是「实现改了、期望没改」这种最难发现的口径漂移。
 */
class GoldenCaseTest {

    /** 黄金用例清单：显式列出，签字与回归都以这份清单为准。 */
    private static final List<String> CASE_IDS = List.of(
        "chain", "diamond", "night-calendar", "mid-lock", "forced-start", "bench5000");

    static Stream<String> caseIds() {
        return CASE_IDS.stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("caseIds")
    @DisplayName("黄金用例：重算结果与签字期望一致")
    void goldenCaseMatchesExpectation(String caseId) {
        GoldenCase golden = GoldenCaseLoader.load(caseId);

        ScheduleResult result = run(golden);

        assertTimes(golden, result);
        assertConflicts(golden, result);
    }

    @org.junit.jupiter.api.Test
    @DisplayName("5000 任务基准：整体 < 1s、纯计算 < 50ms")
    void bench5000MeetsBudget() {
        GoldenCase golden = GoldenCaseLoader.load("bench5000");

        long beginNs = System.nanoTime();
        ScheduleResult result = run(golden);
        long totalMs = (System.nanoTime() - beginNs) / 1_000_000;
        long computeMs = result.closureMs() + result.forwardMs();

        assertThat(totalMs).as("5000 任务重算的总耗时")
            .isLessThan(golden.budget().totalMs());
        assertThat(computeMs).as("5000 任务重算的纯计算耗时")
            .isLessThan(golden.budget().computeMs());
    }

    // ------------------------------------------------------------------
    // 执行
    // ------------------------------------------------------------------

    private ScheduleResult run(GoldenCase golden) {
        List<Task> tasks = golden.buildTasks();
        List<Dependency> deps = golden.buildDependencies();
        Map<Long, Task> byPk = new LinkedHashMap<>();
        List<Long> pks = new java.util.ArrayList<>(tasks.size());
        for (Task task : tasks) {
            byPk.put(task.id(), task);
            pks.add(task.id());
        }
        DependencyGraph graph = DependencyGraph.build(pks, deps);
        CalendarCalculator clock = CalendarCalculator.of(golden.buildCalendar());
        Scheduler scheduler = new Scheduler(clock, new ConstraintResolver(clock));
        return scheduler.forwardPass(TopoSort.of(graph), graph, byPk, deps,
            golden.seeds(), golden.projectStart());
    }

    // ------------------------------------------------------------------
    // 断言
    // ------------------------------------------------------------------

    /** 变更后每个任务的时间要与期望一致，且变更任务集合不多不少。 */
    private void assertTimes(GoldenCase golden, ScheduleResult result) {
        Map<Long, TimeRange> actual = new LinkedHashMap<>();
        for (TaskShift shift : result.changes()) {
            actual.put(shift.taskPk(), shift.after());
        }
        if (golden.generate() != null) {
            assertGeneratedTimes(golden, actual);
            return;
        }
        assertThat(actual.keySet())
            .as("用例 %s 的变更任务集合", golden.id())
            .containsExactlyInAnyOrderElementsOf(golden.expected().keySet());
        for (Map.Entry<Long, GoldenCase.ExpectedTime> entry : golden.expected().entrySet()) {
            TimeRange after = actual.get(entry.getKey());
            assertThat(after).as("任务 %s 的重算结果", entry.getKey()).isNotNull();
            assertThat(after.start()).as("任务 %s 的开始时刻", entry.getKey())
                .isEqualTo(Instant.parse(entry.getValue().start()));
            assertThat(after.finish()).as("任务 %s 的完成时刻", entry.getKey())
                .isEqualTo(Instant.parse(entry.getValue().finish()));
        }
    }

    /**
     * 生成型用例的期望由规则给出：第 i 个任务顺延 i 个工期。
     *
     * <p>不写成 5000 行 JSON：基准用例的输入有 5000 个任务，
     * 数据文件既难读又难 diff，规则变了期望值一眼就能看出来。
     */
    private void assertGeneratedTimes(GoldenCase golden, Map<Long, TimeRange> actual) {
        int size = golden.generate().size();
        int duration = golden.generate().durationMinutes();
        assertThat(actual).as("基准用例的变更任务数").hasSize(size - 1);
        for (int i = 1; i < size; i++) {
            Instant expectedStart = golden.projectStart().plus(Duration.ofMinutes((long) i * duration));
            TimeRange after = actual.get((long) i);
            assertThat(after).as("第 %d 个任务的重算结果", i).isNotNull();
            assertThat(after.start()).as("第 %d 个任务的开始时刻", i).isEqualTo(expectedStart);
            assertThat(after.finish()).as("第 %d 个任务的完成时刻", i)
                .isEqualTo(expectedStart.plus(Duration.ofMinutes(duration)));
        }
    }

    /** 冲突清单要与期望一致：锁定节点被上游挤掉要报冲突，不该报的不能报。 */
    private void assertConflicts(GoldenCase golden, ScheduleResult result) {
        assertThat(result.conflicts())
            .as("用例 %s 的冲突清单", golden.id())
            .extracting(ScheduleConflict::taskPk)
            .containsExactlyInAnyOrderElementsOf(golden.expectedConflictTasks());
    }
}
