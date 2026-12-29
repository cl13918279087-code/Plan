package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.report.ReportService;
import com.bank.cutplan.application.schedule.BaselineDiffService;
import com.bank.cutplan.application.task.DependencyCommandService;
import com.bank.cutplan.application.task.EditLockService;
import com.bank.cutplan.application.task.TaskCommandService;
import com.bank.cutplan.application.task.TaskInspectionService;
import com.bank.cutplan.application.task.TaskPageQueryService;
import com.bank.cutplan.application.task.TaskPathService;
import com.bank.cutplan.application.task.TaskQueryService;
import com.bank.cutplan.application.task.TaskSchedulePorts;
import com.bank.cutplan.application.task.TaskStructureService;
import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanListRepository;
import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanRepository;
import com.bank.cutplan.infrastructure.plan.persistence.PlanListMapper;
import com.bank.cutplan.infrastructure.plan.persistence.PlanMapper;
import com.bank.cutplan.infrastructure.task.lock.RedisEditLockStore;
import com.bank.cutplan.infrastructure.task.persistence.TaskIdMapper;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanListRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.task.domain.query.TaskQueryPort;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.EditLockStore;
import com.bank.cutplan.task.domain.repository.TaskIdSequenceRepository;
import com.bank.cutplan.task.domain.repository.TaskIdVoidRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import com.bank.cutplan.task.domain.service.DurationAggregator;
import com.bank.cutplan.task.domain.service.HierarchyValidator;
import com.bank.cutplan.task.domain.service.ProgressAggregator;
import com.bank.cutplan.task.domain.service.TaskIdGenerator;
import com.bank.cutplan.task.domain.service.WbsOrchestrator;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 组合根：把领域服务、仓储实现、应用服务接起来。
 *
 * <p>装配只写在这一处，好处是模块间依赖方向不靠"谁扫描到谁"决定；
 * 领域服务全是显式 new，容器里没有隐藏的单例。
 */
@Configuration
@MapperScan({
    "com.bank.cutplan.infrastructure.task.persistence",
    "com.bank.cutplan.infrastructure.plan.persistence",
    // 自定义字段映射（S-18b）：仓储实现自己挂 @Component，这里只需扫到 Mapper 接口
    "com.bank.cutplan.infrastructure.meta.persistence",
    // 用户姓名映射（S-39）：同样只扫 Mapper 接口，仓储实现自己挂 @Component
    "com.bank.cutplan.infrastructure.user.persistence"
})
public class TaskWiring {

    @Bean
    public PlanRepository planRepository(PlanMapper mapper) {
        return new MyBatisPlanRepository(mapper);
    }

    /** 计划列表读模型（D-13）：与详情仓储分开装配，职责不混。 */
    @Bean
    public PlanListRepository planListRepository(PlanListMapper mapper) {
        return new MyBatisPlanListRepository(mapper);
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
    public ProgressAggregator progressAggregator(TaskRepository taskRepo) {
        return new ProgressAggregator(taskRepo);
    }

    @Bean
    public TaskCommandService taskCommandService(TaskRepository taskRepo,
                                                 PlanRepository planRepo,
                                                 TaskIdGenerator idGenerator,
                                                 WbsOrchestrator orchestrator,
                                                 EditLockService lockService,
                                                 AuditLogRepository auditLog,
                                                 TaskSchedulePorts schedulePorts) {
        return new TaskCommandService(taskRepo, planRepo, idGenerator, orchestrator, lockService,
            auditLog, schedulePorts);
    }

    @Bean
    public TaskSchedulePorts taskSchedulePorts(PlanCalendarRepository calendarRepo,
                                               DependencyRepository depRepo) {
        return new TaskSchedulePorts(calendarRepo, depRepo);
    }

    @Bean
    public TaskQueryService taskQueryService(TaskRepository taskRepo, PlanRepository planRepo) {
        return new TaskQueryService(taskRepo, planRepo);
    }

    @Bean
    public TaskPageQueryService taskPageQueryService(TaskQueryPort queryPort,
                                                     TaskRepository taskRepo,
                                                     PlanRepository planRepo,
                                                     TaskQueryService queryService) {
        return new TaskPageQueryService(queryPort, taskRepo, planRepo, queryService);
    }

    @Bean
    public TaskStructureService taskStructureService(TaskRepository taskRepo,
                                                     PlanRepository planRepo,
                                                     HierarchyValidator validator,
                                                     WbsOrchestrator orchestrator,
                                                     EditLockService lockService) {
        return new TaskStructureService(taskRepo, planRepo, validator, orchestrator, lockService);
    }

    /**
     * 编辑锁（T-S3-10，设计 §8.3）。
     *
     * <p>存 Redis：锁要跨会话共享，内存 Map 只能挡住同一个进程里的两个人。
     * Redis 连不上时由实现自己兜住异常降级为无锁模式，不让整个编辑功能跟着挂
     * （锁是体验优化，乐观锁才是底线）。
     */
    @Bean
    public EditLockStore editLockStore(StringRedisTemplate redis) {
        return new RedisEditLockStore(redis);
    }

    @Bean
    public EditLockService editLockService(EditLockStore lockStore, TaskRepository taskRepo) {
        return new EditLockService(lockStore, taskRepo);
    }

    @Bean
    public DependencyCommandService dependencyCommandService(TaskRepository taskRepo,
                                                             DependencyRepository depRepo,
                                                             PlanRepository planRepo,
                                                             AuditLogRepository auditLog) {
        return new DependencyCommandService(taskRepo, depRepo, planRepo, auditLog);
    }

    /** 任务检查器入口（S-08b）：与重算同源取数（整计划任务 + 依赖 + 同一时钟）。 */
    @Bean
    public TaskInspectionService taskInspectionService(TaskRepository taskRepo,
                                                       PlanRepository planRepo,
                                                       DependencyRepository depRepo,
                                                       PlanCalendarRepository calendarRepo,
                                                       AuditLogRepository auditLog) {
        return new TaskInspectionService(taskRepo, planRepo, depRepo, calendarRepo, auditLog);
    }

    /** 任务路径分析入口（S-10 / S-10b）：与重算、检查器同源取数（整计划任务 + 依赖 + 同一时钟）。 */
    @Bean
    public TaskPathService taskPathService(TaskRepository taskRepo,
                                           PlanRepository planRepo,
                                           DependencyRepository depRepo,
                                           PlanCalendarRepository calendarRepo) {
        return new TaskPathService(taskRepo, planRepo, depRepo, calendarRepo);
    }

    /** 内置报告入口（S-17b）：四张只读报告，偏差看板复用基线对比服务。 */
    @Bean
    public ReportService reportService(TaskRepository taskRepo,
                                       PlanRepository planRepo,
                                       BaselineDiffService baselineDiffService) {
        return new ReportService(taskRepo, planRepo, baselineDiffService);
    }
}
