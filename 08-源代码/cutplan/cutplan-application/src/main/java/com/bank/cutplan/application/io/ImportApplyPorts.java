package com.bank.cutplan.application.io;

import com.bank.cutplan.io.domain.repository.ImportJobRepository;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.repository.ChangeSetRepository;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.util.Objects;

/**
 * 导入应用依赖的仓储集合（T-S4-05）。
 *
 * <p>为什么收成一个对象：依赖一多，构造函数的参数就会超过七个（Checkstyle 硬规则）。
 * 与其拆成一堆互相搭配的构造函数，不如把依赖表一次列全——
 * 顺带也让「这个用例到底碰了哪些存储」一眼可见。
 *
 * <p>与 {@code ReschedulePorts} 同样的道理：应用层只认端口，
 * 端口的实现由组合根接上。
 */
public final class ImportApplyPorts {

    private final ImportJobRepository jobRepository;
    private final PlanRepository planRepository;
    private final PlanMemberRepository memberRepository;
    private final TaskRepository taskRepository;
    private final ChangeSetRepository changeSetRepository;
    private final AuditLogRepository auditLog;
    private final DependencyRepository dependencyRepository;

    public ImportApplyPorts(ImportJobRepository jobRepository, PlanRepository planRepository,
                            PlanMemberRepository memberRepository, TaskRepository taskRepository,
                            ChangeSetRepository changeSetRepository, AuditLogRepository auditLog,
                            DependencyRepository dependencyRepository) {
        this.jobRepository = Objects.requireNonNull(jobRepository);
        this.planRepository = Objects.requireNonNull(planRepository);
        this.memberRepository = Objects.requireNonNull(memberRepository);
        this.taskRepository = Objects.requireNonNull(taskRepository);
        this.changeSetRepository = Objects.requireNonNull(changeSetRepository);
        this.auditLog = Objects.requireNonNull(auditLog);
        this.dependencyRepository = Objects.requireNonNull(dependencyRepository);
    }

    public ImportJobRepository jobRepository() {
        return jobRepository;
    }

    public PlanRepository planRepository() {
        return planRepository;
    }

    public PlanMemberRepository memberRepository() {
        return memberRepository;
    }

    public TaskRepository taskRepository() {
        return taskRepository;
    }

    public ChangeSetRepository changeSetRepository() {
        return changeSetRepository;
    }

    public AuditLogRepository auditLog() {
        return auditLog;
    }

    public DependencyRepository dependencyRepository() {
        return dependencyRepository;
    }
}
