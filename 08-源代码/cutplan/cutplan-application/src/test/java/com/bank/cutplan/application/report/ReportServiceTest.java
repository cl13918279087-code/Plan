package com.bank.cutplan.application.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.application.report.ReportService.CriticalReport;
import com.bank.cutplan.application.report.ReportService.CriticalRow;
import com.bank.cutplan.application.report.ReportService.DeviationReason;
import com.bank.cutplan.application.report.ReportService.DeviationReport;
import com.bank.cutplan.application.report.ReportService.OverdueReport;
import com.bank.cutplan.application.report.ReportService.WeeklyReport;
import com.bank.cutplan.application.schedule.BaselineDiffService;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.model.BaselineDiff;
import com.bank.cutplan.schedule.domain.model.BaselineDiff.Kind;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ClockSupport;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 需求 V2.0 · 4.21.1：四张内置报告（计数与明细必须一致，不允许另算一套）。
 *
 * <p>最要命的静默错：未排期任务被当 0 分钟偏差/0 逾期报出来、里程碑在站会清单里重复三次、
 * 非活动任务还留在报告里占一行、时差为空被当 0 变成「关键任务」。
 */
class ReportServiceTest {

    private static final long PLAN_ID = 4096L;
    /** 2026-12-24 12:00（Asia/Shanghai，周四）。 */
    private static final Instant NOW = Instant.parse("2026-12-24T04:00:00Z");

    private CapturingTaskRepo taskRepo;
    private ReportService service;
    private BaselineDiff stubDiff;
    private Clock originalClock;

    @BeforeEach
    void setUp() {
        originalClock = ClockSupport.clock();
        ClockSupport.install(Clock.fixed(NOW, ZoneOffset.UTC));
        taskRepo = new CapturingTaskRepo();
        Plan plan = Plan.create("P-R", "报告测试计划", "B-1",
            TimeRange.of(NOW.minusSeconds(86400 * 10), NOW.plusSeconds(86400 * 10)), 1L);
        plan.restoreIdentity(PLAN_ID, PlanStatus.DRAFT, 1L);
        PlanRepository planRepo = id -> PLAN_ID == id ? Optional.of(plan) : Optional.empty();
        stubDiff = null;
        BaselineDiffService diffService = new BaselineDiffService(null, null, null, null, null) {
            @Override
            public BaselineDiff compare(long planId, Long baselineId) {
                return stubDiff;
            }
        };
        service = new ReportService(taskRepo, planRepo, diffService);
    }

    @AfterEach
    void restoreClock() {
        ClockSupport.install(originalClock);
    }

    // ------------------------------------------------------------------ ① 逾期

    @Test
    @DisplayName("逾期：只收已过完成时刻且进度未 100% 的活动任务，按延误降序，合计等于逐行之加")
    void overdueFiltersAndSorts() {
        taskRepo.save(scheduled(1L, "2026-12-23T04:00:00Z", "2026-12-23T04:00:00Z", 50));
        taskRepo.save(scheduled(2L, "2026-12-23T00:00:00Z", "2026-12-24T00:00:00Z", 0));
        taskRepo.save(scheduled(3L, "2026-12-25T00:00:00Z", "2026-12-25T00:00:00Z", 0));
        taskRepo.save(scheduled(4L, "2026-12-22T00:00:00Z", "2026-12-23T00:00:00Z", 100));
        Task off = scheduled(5L, "2026-12-22T00:00:00Z", "2026-12-23T00:00:00Z", 0);
        off.deactivate();
        taskRepo.save(off);
        taskRepo.save(unscheduled(6L));
        taskRepo.save(scheduled(7L, "2026-12-23T04:00:00Z", "2026-12-24T04:00:00Z", 0));

        OverdueReport report = service.overdue(PLAN_ID);

        assertThat(report.rows()).extracting("taskPk").containsExactly(1L, 2L);
        assertThat(report.count()).isEqualTo(2);
        assertThat(report.rows().get(0).delayMinutes()).isEqualTo(1440L);
        assertThat(report.rows().get(1).delayMinutes()).isEqualTo(240L);
        assertThat(report.totalDelayMinutes()).isEqualTo(1680L);
    }

    // ------------------------------------------------------------------ ② 本周

    @Test
    @DisplayName("本周：按上海自然周（周一 00:00 起），里程碑只进里程碑桶不重复计")
    void weeklyBuckets() {
        taskRepo.save(scheduled(1L, "2026-12-21T02:00:00Z", "2026-12-22T02:00:00Z", 30));
        taskRepo.save(scheduled(2L, "2026-12-18T02:00:00Z", "2026-12-21T05:00:00Z", 60));
        Task milestone = scheduled(3L, "2026-12-22T06:00:00Z", "2026-12-22T06:00:00Z", 0);
        milestone.markMilestone(true);
        taskRepo.save(milestone);
        // 下周一 00:00（上海）= 2026-12-27T16:00Z，闭区间外
        taskRepo.save(scheduled(4L, "2026-12-27T16:00:00Z", "2026-12-27T17:00:00Z", 0));
        // 本周一 00:00 的前一分钟结束：不算本周完成；但它的开始在前一周，跨周任务按「这半周」算
        taskRepo.save(scheduled(5L, "2026-12-20T15:58:00Z", "2026-12-20T15:59:00Z", 0));
        // 恰好在本周一 00:00 开始：下界是闭区间，必须算进本周
        taskRepo.save(scheduled(6L, "2026-12-20T16:00:00Z", "2026-12-20T16:01:00Z", 0));
        // 未排期任务不进本周任何一张表（不报成「本周 0 时刻」）
        taskRepo.save(unscheduled(7L));

        WeeklyReport report = service.weekly(PLAN_ID);

        assertThat(report.weekStart()).isEqualTo(Instant.parse("2026-12-20T16:00:00Z"));
        assertThat(report.weekEnd()).isEqualTo(Instant.parse("2026-12-27T16:00:00Z"));
        assertThat(report.starts()).extracting("taskPk").containsExactly(6L, 1L);
        assertThat(report.finishes()).extracting("taskPk").containsExactly(6L, 2L, 1L);
        assertThat(report.milestones()).extracting("taskPk").containsExactly(3L);
        assertThat(report.milestones().get(0).milestone()).isTrue();
    }

    // ------------------------------------------------------------------ ③ 关键任务

    @Test
    @DisplayName("关键看板：时差升序、空时差排最后不当 0、非关键与非活动都不进且不参与取数")
    void criticalBoard() {
        taskRepo.save(scheduled(1L, "2026-12-24T00:00:00Z", "2026-12-24T01:00:00Z", 0));
        taskRepo.save(scheduled(2L, "2026-12-24T00:00:00Z", "2026-12-24T01:00:00Z", 0));
        taskRepo.save(scheduled(3L, "2026-12-24T00:00:00Z", "2026-12-24T01:00:00Z", 0));
        taskRepo.save(scheduled(4L, "2026-12-24T00:00:00Z", "2026-12-24T01:00:00Z", 0));
        Task off = scheduled(5L, "2026-12-24T00:00:00Z", "2026-12-24T01:00:00Z", 0);
        off.deactivate();
        taskRepo.save(off);
        // 尚未重算（无派生行）的任务不进关键看板
        taskRepo.save(scheduled(6L, "2026-12-24T00:00:00Z", "2026-12-24T01:00:00Z", 0));
        taskRepo.updateDerivedBatch(List.of(
            new TaskRepository.DerivedUpdate(1L, true, 120),
            new TaskRepository.DerivedUpdate(2L, true, 0),
            new TaskRepository.DerivedUpdate(3L, true, null),
            new TaskRepository.DerivedUpdate(4L, false, 0),
            new TaskRepository.DerivedUpdate(5L, true, 0)), 1L);

        CriticalReport report = service.critical(PLAN_ID);

        assertThat(report.rows()).extracting("taskPk").containsExactly(2L, 1L, 3L);
        assertThat(report.count()).isEqualTo(3);
        List<CriticalRow> rows = report.rows();
        assertThat(rows.get(2).totalFloatMinutes()).isNull();
        assertThat(taskRepo.lastDerivedQuery()).doesNotContain(5L);
    }

    // ------------------------------------------------------------------ ④ 偏差看板

    @Test
    @DisplayName("偏差看板：前 10 截断、原因三分（传导/自身/混合/无）、受影响主键只认完成偏差为正")
    void deviationBoard() {
        List<BaselineDiff.TaskDeviation> tasks = new ArrayList<>();
        tasks.add(dev(1L, 400, 0, 400));
        tasks.add(dev(2L, 300, 300, 0));
        tasks.add(dev(3L, 200, 100, 100));
        tasks.add(dev(4L, -60, 0, -60));
        for (long pk = 10; pk < 17; pk++) {
            tasks.add(dev(pk, 10, 0, 10));
        }
        tasks.add(new BaselineDiff.TaskDeviation(90L, "9", "新增任务", Kind.ADDED, null, null, null));
        tasks.add(new BaselineDiff.TaskDeviation(91L, "9.1", "不可比", Kind.UNCOMPARABLE,
            null, null, null));
        stubDiff = new BaselineDiff(7L, 3, tasks,
            new BaselineDiff.Summary(11, 1, 0, 1, 0, 400, 10, 300, 700));

        DeviationReport report = service.deviation(PLAN_ID, 7L);

        assertThat(report.baselineId()).isEqualTo(7L);
        assertThat(report.baselineNo()).isEqualTo(3);
        assertThat(report.top()).hasSize(10);
        assertThat(report.top()).extracting("taskPk")
            .containsExactly(1L, 2L, 3L, 10L, 11L, 12L, 13L, 14L, 15L, 16L);
        assertThat(report.top().get(0).reason()).isEqualTo(DeviationReason.SELF);
        assertThat(report.top().get(1).reason()).isEqualTo(DeviationReason.PROPAGATED);
        assertThat(report.top().get(2).reason()).isEqualTo(DeviationReason.MIXED);
        assertThat(report.affectedTaskPks()).hasSize(10).doesNotContain(4L, 90L, 91L);
    }

    @Test
    @DisplayName("偏差看板：完成偏差全非正时原因落 NONE，不硬编成自身偏差")
    void deviationReasonNone() {
        stubDiff = new BaselineDiff(7L, 3,
            List.of(dev(4L, -60, 0, -60), dev(5L, 0, 0, 0)),
            new BaselineDiff.Summary(2, 0, 0, 0, 0, 0, 0, 0, 0));

        DeviationReport report = service.deviation(PLAN_ID, null);

        assertThat(report.top()).extracting("reason")
            .containsExactly(DeviationReason.NONE, DeviationReason.NONE);
        assertThat(report.affectedTaskPks()).isEmpty();
    }

    // ------------------------------------------------------------------ 计划不存在

    @Test
    @DisplayName("计划不存在：逾期/本周/关键三张都抛 E20002，不返回空报告")
    void unknownPlan() {
        assertThatThrownBy(() -> service.overdue(999L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E20002);
        assertThatThrownBy(() -> service.weekly(999L)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.critical(999L)).isInstanceOf(BusinessException.class);
    }

    // ------------------------------------------------------------------

    private static BaselineDiff.TaskDeviation dev(long pk, int finish, int propagated, int self) {
        return new BaselineDiff.TaskDeviation(pk, String.valueOf(pk), "任务" + pk, Kind.COMPARABLE,
            null, null, new BaselineDiff.Deviation(propagated + self, finish, 0, propagated, self));
    }

    private static Task scheduled(long pk, String start, String finish, int progress) {
        Task task = Task.create(PLAN_ID, TaskId.ofSequence((int) pk), "任务" + pk, null,
            WbsCode.root((int) pk), (int) pk);
        task.restoreIdentity(pk, 0);
        task.changeTime(TimeRange.of(Instant.parse(start), Instant.parse(finish)),
            ChangeCause.MANUAL, true);
        if (progress > 0) {
            task.changeStatus(progress >= 100
                ? com.bank.cutplan.task.domain.model.TaskStatus.DONE
                : com.bank.cutplan.task.domain.model.TaskStatus.IN_PROGRESS, progress);
        }
        return task;
    }

    private static Task unscheduled(long pk) {
        Task task = Task.create(PLAN_ID, TaskId.ofSequence((int) pk), "未排期" + pk, null,
            WbsCode.root((int) pk), (int) pk);
        task.restoreIdentity(pk, 0);
        return task;
    }

    /** 记录关键看板取派生字段时传进来的主键（用来钉「非活动任务不参与取数」）。 */
    private static class CapturingTaskRepo extends InMemoryTaskRepository {

        private final List<Long> queried = new ArrayList<>();

        @Override
        public List<ScheduleDerived> findScheduleDerived(List<Long> taskPks) {
            queried.clear();
            queried.addAll(taskPks);
            return super.findScheduleDerived(taskPks);
        }

        List<Long> lastDerivedQuery() {
            return queried;
        }
    }
}
