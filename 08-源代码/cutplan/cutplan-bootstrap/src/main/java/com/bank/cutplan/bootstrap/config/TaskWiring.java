package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.task.DependencyCommandService;
import com.bank.cutplan.application.task.TaskCommandService;
import com.bank.cutplan.application.task.TaskQueryService;
import com.bank.cutplan.application.task.TaskStructureService;
import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanRepository;
import com.bank.cutplan.infrastructure.plan.persistence.PlanMapper;
import com.bank.cutplan.infrastructure.task.persistence.TaskIdMapper;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskIdSequenceRepository;
import com.bank.cutplan.task.domain.repository.TaskIdVoidRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import com.bank.cutplan.task.domain.service.DurationAggregator;
import com.bank.cutplan.task.domain.service.HierarchyValidator;
import com.bank.cutplan.task.domain.service.TaskIdGenerator;
import com.bank.cutplan.task.domain.service.WbsOrchestrator;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 组合根：把领域服务、仓储实现、应用服务接起来。
 *
 * <p>装配只写在这一处，好处是模块间依赖方向不靠"谁扫描到谁"决定；
 * 领域服务全是显式 new，容器里没有隐藏的单例。
 */
@Configuration
@MapperScan({
    "com.bank.cutplan.infrastructure.task.persistence",
    "com.bank.cutplan.infrastructure.plan.persistence"
})
public class TaskWiring {

    @Bean
    public PlanRepository planRepository(PlanMapper mapper) {
        return new MyBatisPlanRepository(mapper);
    }

    @Bean
    public TaskIdSequenceRepository taskIdSequenceRepository(TaskIdMapper mapper) {
        return new TaskIdMapper.SequenceRepo(mapper);
    }

    @Bean
    public TaskIdVoidRepository taskIdVoidRepository(TaskIdMapper mapper) {
        return new TaskIdMapper.VoidRepo(mapper);
    }

    @Bean
    public TaskIdGenerator taskIdGenerator(TaskIdSequenceRepository sequenceRepo,
                                           TaskIdVoidRepository voidRepo,
                                           TaskRepository taskRepo) {
        return new TaskIdGenerator(sequenceRepo, voidRepo, taskRepo);
    }

    @Bean
    public WbsOrchestrator wbsOrchestrator(TaskRepository taskRepo) {
        return new WbsOrchestrator(taskRepo);
    }

    @Bean
    public HierarchyValidator hierarchyValidator(TaskRepository taskRepo) {
        return new HierarchyValidator(taskRepo);
    }

    @Bean
    public DurationAggregator durationAggregator(TaskRepository taskRepo) {
        return new DurationAggregator(taskRepo);
    }

    @Bean
    public TaskCommandService taskCommandService(TaskRepository taskRepo,
                                                 PlanRepository planRepo,
                                                 TaskIdGenerator idGenerator,
                                                 WbsOrchestrator orchestrator) {
        return new TaskCommandService(taskRepo, planRepo, idGenerator, orchestrator);
    }

    @Bean
    public TaskQueryService taskQueryService(TaskRepository taskRepo, PlanRepository planRepo) {
        return new TaskQueryService(taskRepo, planRepo);
    }

    @Bean
    public TaskStructureService taskStructureService(TaskRepository taskRepo,
                                                     PlanRepository planRepo,
                                                     HierarchyValidator validator,
                                                     WbsOrchestrator orchestrator) {
        return new TaskStructureService(taskRepo, planRepo, validator, orchestrator);
    }

    @Bean
    public DependencyCommandService dependencyCommandService(TaskRepository taskRepo,
                                                             DependencyRepository depRepo,
                                                             PlanRepository planRepo,
                                                             AuditLogRepository auditLog) {
        return new DependencyCommandService(taskRepo, depRepo, planRepo, auditLog);
    }
}
