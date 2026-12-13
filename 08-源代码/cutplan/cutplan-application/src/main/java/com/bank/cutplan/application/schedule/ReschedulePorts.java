package com.bank.cutplan.application.schedule;

import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.model.SchedulePreview;
import com.bank.cutplan.schedule.domain.repository.ChangeSetRepository;
import com.bank.cutplan.schedule.domain.repository.PreviewStore;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.util.Objects;

/**
 * 重算服务依赖的仓储集合（T-S2-10）。
 *
 * <p>为什么收成一个对象：依赖一多，构造函数的参数就会超过七个（Checkstyle 硬规则）。
 * 与其拆成一堆互相搭配的构造函数，不如把依赖表一次列全——
 * 顺带也让「这个用例到底碰了哪些存储」一眼可见。
 *
 * <p>只收仓储端口；拓扑序缓存与令牌有效期属于服务自己的运行时配置，
 * 留在服务构造函数里更合适。
 */
public final class ReschedulePorts {

    private final TaskRepository taskRepo;
    private final DependencyRepository depRepo;
    private final PlanRepository planRepo;
    private final PlanCalendarRepository calendarRepo;
    private final ChangeSetRepository changeSetRepo;
    private final AuditLogRepository auditLog;
    private final PreviewStore<SchedulePreview> previewStore;

    public ReschedulePorts(TaskRepository taskRepo, DependencyRepository depRepo,
                           PlanRepository planRepo, PlanCalendarRepository calendarRepo,
                           ChangeSetRepository changeSetRepo, AuditLogRepository auditLog,
                           PreviewStore previewStore) {
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
        this.depRepo = Objects.requireNonNull(depRepo, "depRepo");
        this.planRepo = Objects.requireNonNull(planRepo, "planRepo");
        this.calendarRepo = Objects.requireNonNull(calendarRepo, "calendarRepo");
        this.changeSetRepo = Objects.requireNonNull(changeSetRepo, "changeSetRepo");
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
        this.previewStore = Objects.requireNonNull(previewStore, "previewStore");
    }

    public TaskRepository taskRepo() {
        return taskRepo;
    }

    public DependencyRepository depRepo() {
        return depRepo;
    }

    public PlanRepository planRepo() {
        return planRepo;
    }

    public PlanCalendarRepository calendarRepo() {
        return calendarRepo;
    }

    public ChangeSetRepository changeSetRepo() {
        return changeSetRepo;
    }

    public AuditLogRepository auditLog() {
        return auditLog;
    }

    public PreviewStore previewStore() {
        return previewStore;
    }
}
