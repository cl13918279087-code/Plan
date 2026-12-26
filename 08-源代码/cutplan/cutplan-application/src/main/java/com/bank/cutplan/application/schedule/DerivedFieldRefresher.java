package com.bank.cutplan.application.schedule;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.model.CriticalPathResult;
import com.bank.cutplan.schedule.domain.service.CalendarCalculator;
import com.bank.cutplan.schedule.domain.service.CriticalPathAnalyzer;
import com.bank.cutplan.schedule.domain.service.DependencyGraph;
import com.bank.cutplan.schedule.domain.service.TopoSort;
import com.bank.cutplan.schedule.domain.service.WorkingTimeCalculator;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 关键路径派生字段刷新器（S-03 / S-03b，需求 4.13.2）。
 *
 * <p>重算落库（{@link RescheduleService}）与撤销回退（{@link UndoService}）都要把
 * {@code is_critical}/{@code total_float_minutes} 按落库后的真实时间重算一遍，
 * 否则撤销成功后甘特标红与关键路径筛选会停留在撤销前的值（L-83）。
 *
 * <p>取数口径：必须重读库里的任务（不是内存里的预览对象），拿到的是写入后的新时间。
 * 传全计划每个任务一行（未排期 critical=false、float=null）：整行覆盖才能把
 * 「上一轮关键、这一轮不再关键」的旧标记抹掉。
 *
 * <p>写失败或写入行数不符直接抛错，由调用方的 {@code @Transactional} 整体回滚，
 * 不留半套标记。
 */
public class DerivedFieldRefresher {

    private final TaskRepository taskRepo;
    private final DependencyRepository depRepo;
    private final PlanRepository planRepo;
    private final PlanCalendarRepository calendarRepo;

    public DerivedFieldRefresher(TaskRepository taskRepo, DependencyRepository depRepo,
                                 PlanRepository planRepo, PlanCalendarRepository calendarRepo) {
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
        this.depRepo = Objects.requireNonNull(depRepo, "depRepo");
        this.planRepo = Objects.requireNonNull(planRepo, "planRepo");
        this.calendarRepo = Objects.requireNonNull(calendarRepo, "calendarRepo");
    }

    /**
     * 按计划主键刷新（撤销路径手上只有 planId）。
     *
     * @throws BusinessException 计划不存在（E20002）
     */
    public void refresh(Long planId, long operatorId) {
        Plan plan = planRepo.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        refresh(plan, operatorId);
    }

    /** 按已加载的计划刷新（重算路径已有 plan 实例）。 */
    public void refresh(Plan plan, long operatorId) {
        Map<Long, Task> tasks = new LinkedHashMap<>();
        for (Task task : taskRepo.findByPlan(plan.id())) {
            tasks.put(task.id(), task);
        }
        List<Dependency> deps = depRepo.findByPlan(plan.id());
        DependencyGraph graph = DependencyGraph.build(tasks.keySet(), deps);
        TopoSort.TopoOrder order = TopoSort.of(graph);
        CriticalPathResult result = new CriticalPathAnalyzer(buildClock(plan, calendarRepo))
            .analyze(order, graph, tasks, deps);
        List<TaskRepository.DerivedUpdate> derived = new ArrayList<>(tasks.size());
        for (Task task : tasks.values()) {
            CriticalPathResult.TaskFloat f = result.tasks().get(task.id());
            if (f == null) {
                derived.add(new TaskRepository.DerivedUpdate(task.id(), false, null));
            } else {
                derived.add(new TaskRepository.DerivedUpdate(task.id(), f.critical(),
                    Math.toIntExact(f.totalFloatMinutes())));
            }
        }
        int affected = taskRepo.updateDerivedBatch(derived, operatorId);
        if (affected != derived.size()) {
            // 读写之间任务被并发改动/软删：整批回滚，不让派生字段与任务表脱节
            throw new BusinessException(ErrorCode.E30220);
        }
    }

    /**
     * 构造工作日历。
     *
     * <p>计划没配日历时退回 7×24：此时「120 分钟」就是 120 分钟的自然时间，
     * 排出来的结果至少是自洽的；配错了日历才会出现「排出来的时间跨度大于工期」的怪事。
     */
    public static WorkingTimeCalculator buildClock(Plan plan, PlanCalendarRepository calendarRepo) {
        Map<Long, PlanCalendar> calendars = new LinkedHashMap<>();
        for (PlanCalendar calendar : calendarRepo.findByPlan(plan.id())) {
            calendars.put(calendar.id(), calendar);
        }
        PlanCalendar fallback = plan.calendarId() == null
            ? null : calendars.get(plan.calendarId());
        if (fallback == null && plan.calendarId() != null) {
            fallback = calendarRepo.findById(plan.calendarId()).orElse(null);
        }
        if (fallback == null) {
            fallback = PlanCalendar.continuous(plan.id(), "默认 7×24");
        }
        return new CalendarCalculator(calendars, fallback);
    }
}
