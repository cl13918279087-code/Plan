package com.bank.cutplan.plan.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.schedule.domain.service.CalendarCalculator;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 模板骨架按新窗口推算时间的领域测试（S-20b3b2a）。
 *
 * <p>钉住的都是「静默算错也没人发现」的口径：
 * <ol>
 *   <li>起点不是窗口起点的原值，而是对齐到可工作时刻后的值（否则任务排在非工作时段里，
 *       前端甘特条会显示在夜间隔壁上却不是首个工作日）；</li>
 *   <li>工期按工作日历累加，跨夜/周末跳过（按自然分钟算会把 5×8 日历的 480 分钟算成半天）；</li>
 *   <li>多前置取最大值、负 lag 退化为「不早于前置开始」；</li>
 *   <li>任务表顺序与拓扑序相反时仍算对（导出顺序不代表依赖方向）。</li>
 * </ol>
 */
class TemplateWindowProjectorTest {

    private static final Instant WINDOW_START = Instant.parse("2027-01-04T00:00:00Z");

    @Test
    @DisplayName("单根任务：起点对齐到工作时段，工期按工作日历累加不为零")
    void singleRootAlignedAndAccumulated() {
        TemplateStructure s = skeleton(task("T1", null, 120, false));

        Map<String, TimeRange> ranges = TemplateWindowProjector.project(s, WINDOW_START,
            clock(DEFAULT), null);

        TimeRange r = ranges.get("T1");
        assertThat(r.durationMinutes()).isEqualTo(120);
        assertThat(r.start()).isEqualTo(WINDOW_START);
    }

    @Test
    @DisplayName("任务表逆拓扑序：后继仍按前置完成时刻推导，不被输入顺序左右")
    void reverseOrderStillFollowsPredecessor() {
        List<TemplateStructure.TemplateTask> tasks = new ArrayList<>();
        tasks.add(task("T2", null, 60, false));
        tasks.add(task("T1", null, 60, false));
        TemplateStructure s = skeleton(tasks);
        s.dependencies.add(dep("T1", "T2", 0));

        Map<String, TimeRange> ranges = TemplateWindowProjector.project(s, WINDOW_START,
            clock(DEFAULT), null);

        assertThat(ranges.get("T2").start()).isEqualTo(ranges.get("T1").finish());
    }

    @Test
    @DisplayName("多前置取最晚完成时刻；lag 叠加在前置完成之后")
    void multiplePredecessorsTakeLatest() {
        List<TemplateStructure.TemplateTask> tasks = new ArrayList<>();
        tasks.add(task("A", null, 60, false));
        tasks.add(task("B", null, 180, false));
        tasks.add(task("C", null, 30, false));
        TemplateStructure s = skeleton(tasks);
        s.dependencies.add(dep("A", "C", 0));
        s.dependencies.add(dep("B", "C", 30));

        Map<String, TimeRange> ranges = TemplateWindowProjector.project(s, WINDOW_START,
            clock(DEFAULT), null);

        Instant expected = ranges.get("B").finish().plusSeconds(30 * 60);
        assertThat(ranges.get("C").start()).isEqualTo(expected);
    }

    @Test
    @DisplayName("负 lag 退化为「不早于前置开始」，不会把后继推到前置开始之前")
    void negativeLagClampsToPredecessorStart() {
        List<TemplateStructure.TemplateTask> tasks = new ArrayList<>();
        tasks.add(task("A", null, 120, false));
        tasks.add(task("B", null, 60, false));
        TemplateStructure s = skeleton(tasks);
        s.dependencies.add(dep("A", "B", -60));

        Map<String, TimeRange> ranges = TemplateWindowProjector.project(s, WINDOW_START,
            clock(DEFAULT), null);

        assertThat(ranges.get("B").start()).isEqualTo(ranges.get("A").start());
    }

    @Test
    @DisplayName("里程碑工期为 0，起止相等（不能因为 addWorking(0) 被推后一格）")
    void milestoneHasZeroDuration() {
        TemplateStructure s = skeleton(task("M", null, 0, true));

        Map<String, TimeRange> ranges = TemplateWindowProjector.project(s, WINDOW_START,
            clock(DEFAULT), null);

        assertThat(ranges.get("M").start()).isEqualTo(ranges.get("M").finish());
    }

    @Test
    @DisplayName("汇总任务：骨架里带的陈旧工期不用，按子孙工期之和推（G-91-1）")
    void summaryIgnoresStaleSkeletonDuration() {
        List<TemplateStructure.TemplateTask> tasks = new ArrayList<>();
        tasks.add(task("S", null, 60, false));       // 骨架里存的是来源计划的旧汇总值
        tasks.add(task("S1", "S", 120, false));
        tasks.add(task("S2", "S", 180, false));
        TemplateStructure s = skeleton(tasks);

        Map<String, TimeRange> ranges = TemplateWindowProjector.project(s, WINDOW_START,
            clock(DEFAULT), null);

        assertThat(ranges.get("S").durationMinutes()).isEqualTo(300);
        assertThat(ranges.get("S").start()).isEqualTo(WINDOW_START);
    }

    @Test
    @DisplayName("汇总任务：界面建的计划汇总存量为 0，套用后仍盖得住子任务（不缩成一个点）")
    void summaryWithZeroStoredDurationStillCoversChildren() {
        List<TemplateStructure.TemplateTask> tasks = new ArrayList<>();
        tasks.add(task("S", null, 0, false));
        tasks.add(task("S1", "S", 120, false));
        TemplateStructure s = skeleton(tasks);

        Map<String, TimeRange> ranges = TemplateWindowProjector.project(s, WINDOW_START,
            clock(DEFAULT), null);

        assertThat(ranges.get("S").durationMinutes()).isEqualTo(120);
        assertThat(ranges.get("S").finish()).isNotEqualTo(ranges.get("S").start());
    }

    @Test
    @DisplayName("汇总任务：嵌套两层与里程碑叶子逐层累加，里程碑计 0")
    void nestedSummarySumsDescendantsAndMilestoneCountsZero() {
        List<TemplateStructure.TemplateTask> tasks = new ArrayList<>();
        tasks.add(task("R", null, 30, false));
        tasks.add(task("S", "R", 45, false));
        tasks.add(task("L1", "S", 60, false));
        tasks.add(task("L2", "S", 120, false));
        tasks.add(task("M", "R", 0, true));
        TemplateStructure s = skeleton(tasks);

        Map<String, TimeRange> ranges = TemplateWindowProjector.project(s, WINDOW_START,
            clock(DEFAULT), null);

        assertThat(ranges.get("S").durationMinutes()).isEqualTo(180);
        assertThat(ranges.get("R").durationMinutes()).isEqualTo(180);
    }

    @Test
    @DisplayName("G-93-1：停用叶子按零工期推算（起止相等），不计入汇总父的有效工期")
    void inactiveLeafIsZeroDuration() {
        TemplateStructure.TemplateTask stopped = task("L2", "S", 120, false);
        stopped.active = false;
        List<TemplateStructure.TemplateTask> tasks = new ArrayList<>();
        tasks.add(task("S", null, 45, false));
        tasks.add(task("L1", "S", 60, false));
        tasks.add(stopped);
        TemplateStructure s = skeleton(tasks);

        Map<String, TimeRange> ranges = TemplateWindowProjector.project(s, WINDOW_START,
            clock(DEFAULT), null);

        assertThat(ranges.get("L2").start()).isEqualTo(ranges.get("L2").finish());
        assertThat(ranges.get("L2").durationMinutes()).isZero();
        assertThat(ranges.get("S").durationMinutes()).isEqualTo(60);
    }

    @Test
    @DisplayName("G-93-1：老骨架 active 缺键（null）仍按活动算，工期不变")
    void missingActiveKeyMeansActive() {
        TemplateStructure.TemplateTask legacy = task("L1", null, 90, false);
        assertThat(legacy.active).isNull();
        TemplateStructure s = skeleton(legacy);

        Map<String, TimeRange> ranges = TemplateWindowProjector.project(s, WINDOW_START,
            clock(DEFAULT), null);

        assertThat(ranges.get("L1").durationMinutes()).isEqualTo(90);
    }

    private static final PlanCalendar DEFAULT = PlanCalendar.continuous(1L, "全天候");

    private static CalendarCalculator clock(PlanCalendar c) {
        return new CalendarCalculator(Map.of(), c);
    }

    private static TemplateStructure skeleton(TemplateStructure.TemplateTask only) {
        List<TemplateStructure.TemplateTask> tasks = new ArrayList<>();
        tasks.add(only);
        return skeleton(tasks);
    }

    private static TemplateStructure skeleton(List<TemplateStructure.TemplateTask> tasks) {
        TemplateStructure s = new TemplateStructure();
        s.tasks = tasks;
        s.dependencies = new ArrayList<>();
        s.members = new ArrayList<>();
        s.fields = new ArrayList<>();
        return s;
    }

    private static TemplateStructure.TemplateTask task(String ref, String parentRef,
                                                       int minutes, boolean milestone) {
        TemplateStructure.TemplateTask t = new TemplateStructure.TemplateTask();
        t.ref = ref;
        t.parentRef = parentRef;
        t.name = "任务" + ref;
        t.durationMinutes = minutes;
        t.milestone = milestone;
        t.sortNo = 1;
        return t;
    }

    private static TemplateStructure.TemplateDependency dep(String from, String to, int lag) {
        TemplateStructure.TemplateDependency d = new TemplateStructure.TemplateDependency();
        d.fromRef = from;
        d.toRef = to;
        d.depType = "FS";
        d.lagMinutes = lag;
        return d;
    }
}