package com.bank.cutplan.application.task;

import com.bank.cutplan.application.schedule.DerivedFieldRefresher;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.model.CriticalPathResult;
import com.bank.cutplan.schedule.domain.model.TaskPath;
import com.bank.cutplan.schedule.domain.service.CriticalPathAnalyzer;
import com.bank.cutplan.schedule.domain.service.DependencyGraph;
import com.bank.cutplan.schedule.domain.service.PathAnalyzer;
import com.bank.cutplan.schedule.domain.service.TopoSort;
import com.bank.cutplan.schedule.domain.service.WorkingTimeCalculator;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 任务路径分析查询入口（需求 V2.0 · 4.16，切片 S-10）。
 *
 * <p>取数口径与 {@link TaskInspectionService}、{@code RescheduleService} 一致：整计划任务 +
 * 整计划依赖 + 同一个 {@code buildClock}，并且关键路径**就在这一层算一次**再喂给
 * {@link PathAnalyzer}——驱动路径的关键标记与 4.13 出自同一次逆推，不存在两套算法各说各话。
 *
 * <p>任务不属于路径里的计划时报 E30222（与检查器、锁接口同口径）：拿 A 计划的 taskPk 去问
 * B 计划会返回 B 计划的链路，接口看似成功而内容全是别人的。
 */
public class TaskPathService {

    private final TaskRepository taskRepo;
    private final PlanRepository planRepo;
    private final DependencyRepository depRepo;
    private final PlanCalendarRepository calendarRepo;
    private final PathAnalyzer analyzer = new PathAnalyzer();

    public TaskPathService(TaskRepository taskRepo, PlanRepository planRepo,
                           DependencyRepository depRepo, PlanCalendarRepository calendarRepo) {
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
        this.planRepo = Objects.requireNonNull(planRepo, "planRepo");
        this.depRepo = Objects.requireNonNull(depRepo, "depRepo");
        this.calendarRepo = Objects.requireNonNull(calendarRepo, "calendarRepo");
    }

    /** 取某计划下某任务的上下游链路与驱动路径。 */
    public TaskPath path(Long planId, Long taskPk) {
        if (planId == null || taskPk == null) {
            throw new BusinessException(ErrorCode.E30222);
        }
        Plan plan = planRepo.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        Task task = taskRepo.findById(taskPk)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30222));
        if (!planId.equals(task.planId())) {
            throw new BusinessException(ErrorCode.E30222);
        }
        Map<Long, Task> byPk = new LinkedHashMap<>();
        for (Task t : taskRepo.findByPlan(planId)) {
            byPk.put(t.id(), t);
        }
        // 刚读到的任务必须进表：列表被并发删除后它会缺席，图里就没有这个节点，
        // 接口会静默返回空链路而不是「任务存在但无上下游」。
        byPk.putIfAbsent(task.id(), task);
        List<Dependency> deps = depRepo.findByPlan(planId);
        WorkingTimeCalculator clock = DerivedFieldRefresher.buildClock(plan, calendarRepo);
        DependencyGraph graph = DependencyGraph.build(byPk.keySet(), deps);
        TopoSort.TopoOrder order = TopoSort.of(graph);
        CriticalPathResult critical = new CriticalPathAnalyzer(clock)
            .analyze(order, graph, byPk, deps);
        return analyzer.analyze(graph, order, byPk, critical, taskPk);
    }
}
