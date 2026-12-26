package com.bank.cutplan.application.gantt;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 甘特视窗取数（A-14）。
 *
 * <p>为什么甘特不能「一次性全量加载」：5000 任务全字段约 3MB JSON，
 * 首屏 2 秒的指标会破。做法是「视窗时间范围 + 分页」，
 * 横向滚动时按新视窗重新取数，已加载的留在前端 Map 里不重复请求。
 *
 * <p>依赖跟着任务一起返回：两端都在视窗内的依赖才画得出来，
 * 跨视窗的依赖由前端画成一条出界的短线。
 */
public class GanttQueryService {

    /** 单页最大条数：防止前端传一个 size=100000 把库拖垮。 */
    public static final int MAX_PAGE_SIZE = 1000;

    private final TaskRepository taskRepo;
    private final DependencyRepository depRepo;
    private final PlanRepository planRepo;

    public GanttQueryService(TaskRepository taskRepo, DependencyRepository depRepo,
                             PlanRepository planRepo) {
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
        this.depRepo = Objects.requireNonNull(depRepo, "depRepo");
        this.planRepo = Objects.requireNonNull(planRepo, "planRepo");
    }

    /**
     * 取甘特视窗数据。
     *
     * @param planId    计划主键
     * @param viewStart 视窗左边界
     * @param viewEnd   视窗右边界
     * @param page      页码，从 1 开始
     * @param size      每页条数
     */
    public GanttWindow load(Long planId, Instant viewStart, Instant viewEnd,
                             int page, int size) {
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(viewStart, "viewStart");
        Objects.requireNonNull(viewEnd, "viewEnd");
        if (viewEnd.isBefore(viewStart)) {
            throw new BusinessException(ErrorCode.E10001, "视窗右边界不能早于左边界");
        }
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);

        Plan plan = planRepo.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));

        int total = taskRepo.countByPlanWindow(planId, viewStart, viewEnd);
        List<Task> tasks = taskRepo.findByPlanWindow(planId, viewStart, viewEnd, safeSize,
            (safePage - 1) * safeSize);

        Set<Long> pks = new HashSet<>();
        List<GanttWindow.GanttTask> ganttTasks = new ArrayList<>(tasks.size());
        for (Task task : tasks) {
            pks.add(task.id());
        }
        // S-05（4.13.3）：关键路径派生字段一次按主键取回，不在查询时现算时差
        Map<Long, TaskRepository.ScheduleDerived> derived = loadDerived(pks);
        Set<Long> criticalPks = new HashSet<>();
        for (Task task : tasks) {
            TaskRepository.ScheduleDerived d = derived.get(task.id());
            GanttWindow.GanttTask row = toGanttTask(task, d);
            if (row.isCritical()) {
                criticalPks.add(task.id());
            }
            ganttTasks.add(row);
        }

        List<GanttWindow.GanttDependency> dependencies = new ArrayList<>();
        for (Dependency dependency : depRepo.findByPlan(planId)) {
            // 只回两端都在本页的依赖：另一端不在，前端本来就画不出这条线
            if (pks.contains(dependency.predecessorId())
                && pks.contains(dependency.successorId())) {
                // 关键连线：两端都在关键路径上。是否「驱动」的那条边留给路径分析（S-10），
                // 甘特只做标红渲染，不另算一套驱动判定。
                boolean depCritical = criticalPks.contains(dependency.predecessorId())
                    && criticalPks.contains(dependency.successorId());
                dependencies.add(new GanttWindow.GanttDependency(dependency.id(),
                    dependency.predecessorId(), dependency.successorId(),
                    dependency.depType(), dependency.lagMinutes(), depCritical));
            }
        }

        return new GanttWindow(plan.id(), ganttTasks, dependencies, total, safePage, safeSize);
    }

    private static GanttWindow.GanttTask toGanttTask(Task task,
                                                      TaskRepository.ScheduleDerived derived) {
        return new GanttWindow.GanttTask(task.id(), task.taskId().value(), task.parentId(),
            task.wbsCode().value(), task.wbsCode().level(), task.isSummary(), task.isMilestone(),
            task.isTimeLocked(), task.name(),
            task.planTime() == null ? null : task.planTime().start(),
            task.planTime() == null ? null : task.planTime().finish(),
            task.duration() == null ? 0 : task.duration().minutes(), task.progress(),
            task.status().name(), task.version(),
            derived != null && derived.critical(),
            derived == null ? null : derived.totalFloatMinutes(), task.active());
    }

    /** 派生字段按主键取回；读不到（已删/未排期）的不补默认关键。 */
    private Map<Long, TaskRepository.ScheduleDerived> loadDerived(Set<Long> pks) {
        if (pks.isEmpty()) {
            return Map.of();
        }
        Map<Long, TaskRepository.ScheduleDerived> map = new HashMap<>();
        for (TaskRepository.ScheduleDerived d : taskRepo.findScheduleDerived(List.copyOf(pks))) {
            map.put(d.taskPk(), d);
        }
        return map;
    }
}
