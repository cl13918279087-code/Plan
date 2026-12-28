package com.bank.cutplan.application.io;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.io.domain.repository.PlanPdfExporter;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 切片 S-37：甘特 PDF 导出用例（需求 4.21.3）取数口径。
 *
 * <p>本类的多数失败都会**静默出纸**：计划不存在时若回落成空计划，用户拿到的是一张
 * 空白 PDF 而不是 E20002；任务为空时若照常查派生字段，真库上就是一条
 * {@code WHERE id IN ()} 的非法 SQL；主键顺序若与任务列表错位，
 * 关键路径红色会标到别人头上。这里逐条钉死，而不是只断言「返回了字节」。
 */
class PlanPdfExportServiceTest {

    private static final long PLAN_ID = 9021L;
    private static final Instant BASE = Instant.parse("2026-12-29T01:00:00Z");

    private CountingTaskRepository taskRepository;
    private CapturingExporter exporter;
    private PlanPdfExportService service;

    @BeforeEach
    void setUp() {
        taskRepository = new CountingTaskRepository();
        exporter = new CapturingExporter();
        service = new PlanPdfExportService(planRepo(PLAN_ID), taskRepository, exporter);
    }

    @Test
    @DisplayName("计划不存在：报 E20002，不取任务也不渲染（否则用户拿到空白 PDF 而非错误）")
    void missingPlanFails() {
        PlanPdfExportService missing = new PlanPdfExportService(planRepo(999L),
            taskRepository, exporter);

        assertThatThrownBy(() -> missing.export(PLAN_ID))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E20002);

        assertThat(taskRepository.findByPlanCalls).isZero();
        assertThat(taskRepository.derivedCalls).isZero();
        assertThat(exporter.calls).isZero();
    }

    @Test
    @DisplayName("计划下没有任务：不查派生字段（空主键集合会发一条非法 IN 查询），导出空表")
    void emptyPlanSkipsDerivedLookup() {
        byte[] out = service.export(PLAN_ID);

        assertThat(out).containsExactly(1);
        assertThat(taskRepository.derivedCalls).isZero();
        assertThat(exporter.calls).isEqualTo(1);
        assertThat(exporter.derived).isEmpty();
        assertThat(exporter.tasks).isEmpty();
    }

    @Test
    @DisplayName("有任务：派生字段按任务主键（同序）批量查，渲染收到同一份任务与派生数据")
    void derivedLookupUsesTaskPksInOrder() {
        Task first = task(11L, 0, 60);
        Task second = task(12L, 60, 180);
        taskRepository.save(first);
        taskRepository.save(second);
        taskRepository.seed(11L, true, 0);
        taskRepository.seed(12L, false, 120);

        byte[] out = service.export(PLAN_ID);

        assertThat(out).containsExactly(2, 3);
        assertThat(taskRepository.derivedCalls).isEqualTo(1);
        assertThat(taskRepository.lastDerivedPks).containsExactly(11L, 12L);
        assertThat(exporter.tasks).extracting(Task::id).containsExactly(11L, 12L);
        assertThat(exporter.derived).extracting(TaskRepository.ScheduleDerived::taskPk)
            .containsExactly(11L, 12L);
        assertThat(exporter.derived).extracting(TaskRepository.ScheduleDerived::critical)
            .containsExactly(true, false);
    }

    @Test
    @DisplayName("构造器三个端口都必填：装配漏一个就 NPE，而不是运行到导出时才空指针")
    void constructorRejectsNulls() {
        assertThatThrownBy(() -> new PlanPdfExportService(null, taskRepository, exporter))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new PlanPdfExportService(planRepo(PLAN_ID), null, exporter))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new PlanPdfExportService(planRepo(PLAN_ID), taskRepository, null))
            .isInstanceOf(NullPointerException.class);
    }

    private static PlanRepository planRepo(long planId) {
        Plan plan = Plan.create("P-PDF", "甘特 PDF 导出测试计划", "B-2",
            TimeRange.of(Instant.now().minus(30, ChronoUnit.DAYS),
                Instant.now().plus(30, ChronoUnit.DAYS)), 1L);
        plan.restoreIdentity(planId, PlanStatus.APPROVED, 1L);
        return id -> planId == id ? Optional.of(plan) : Optional.empty();
    }

    private static Task task(long pk, int startMin, int finishMin) {
        Task t = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), "任务" + pk, null,
            WbsCode.root(1), 1);
        t.restoreIdentity(pk, 0);
        t.changeTime(TimeRange.of(BASE.plusSeconds(startMin * 60L),
            BASE.plusSeconds(finishMin * 60L)), com.bank.cutplan.task.domain.model.ChangeCause.MANUAL,
            true);
        return t;
    }

    /** 记录取数次数：空计划时「有没有多查一次派生字段」是断言重点。 */
    private static class CountingTaskRepository extends InMemoryTaskRepository {
        int findByPlanCalls;
        int derivedCalls;
        List<Long> lastDerivedPks = List.of();

        void seed(long pk, boolean critical, Integer totalFloatMinutes) {
            updateDerivedBatch(List.of(new DerivedUpdate(pk, critical, totalFloatMinutes)), 1L);
        }

        @Override
        public List<Task> findByPlan(Long planId) {
            findByPlanCalls++;
            return super.findByPlan(planId);
        }

        @Override
        public List<ScheduleDerived> findScheduleDerived(List<Long> taskPks) {
            derivedCalls++;
            lastDerivedPks = new ArrayList<>(taskPks);
            return super.findScheduleDerived(taskPks);
        }
    }

    /** 捕获渲染入参：PDF 渲染本身由基础设施测，这里只钉取数口径。 */
    private static class CapturingExporter implements PlanPdfExporter {
        int calls;
        List<Task> tasks = List.of();
        List<TaskRepository.ScheduleDerived> derived = List.of();

        @Override
        public byte[] exportPdf(Plan plan, List<Task> tasks,
                                List<TaskRepository.ScheduleDerived> derived) {
            calls++;
            this.tasks = new ArrayList<>(tasks);
            this.derived = new ArrayList<>(derived);
            return tasks.isEmpty() ? new byte[] {1} : new byte[] {2, 3};
        }
    }
}