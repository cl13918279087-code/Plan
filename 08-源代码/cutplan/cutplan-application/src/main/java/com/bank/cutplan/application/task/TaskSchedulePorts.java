package com.bank.cutplan.application.task;

import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import java.util.Objects;

/**
 * 任务命令服务用到的排程相关端口（工作日历 + 依赖）。
 *
 * <p>为什么聚合：构造函数参数已经到 Checkstyle 的 7 个上限，
 * 再加一个依赖仓储就会越界。与 {@code ReschedulePorts} 同一手法——
 * 把「这个用例会碰哪些存储」收成一个对象，一眼可见。
 */
public final class TaskSchedulePorts {

    private final PlanCalendarRepository calendarRepo;
    private final DependencyRepository depRepo;

    public TaskSchedulePorts(PlanCalendarRepository calendarRepo, DependencyRepository depRepo) {
        this.calendarRepo = Objects.requireNonNull(calendarRepo, "calendarRepo");
        this.depRepo = Objects.requireNonNull(depRepo, "depRepo");
    }

    public PlanCalendarRepository calendarRepo() {
        return calendarRepo;
    }

    public DependencyRepository depRepo() {
        return depRepo;
    }
}
