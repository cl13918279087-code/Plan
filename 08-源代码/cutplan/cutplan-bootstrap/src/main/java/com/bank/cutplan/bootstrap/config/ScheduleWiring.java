package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.schedule.BaselineDiffService;
import com.bank.cutplan.application.schedule.BaselineService;
import com.bank.cutplan.application.schedule.DerivedFieldRefresher;
import com.bank.cutplan.application.schedule.ReschedulePorts;
import com.bank.cutplan.application.schedule.RescheduleService;
import com.bank.cutplan.application.schedule.ScheduleMetricsRecorder;
import com.bank.cutplan.application.schedule.UndoService;
import com.bank.cutplan.application.schedule.TopoOrderCache;
import com.bank.cutplan.infrastructure.audit.persistence.AuditLogMapper;
import com.bank.cutplan.infrastructure.audit.persistence.AuditPartitionMapper;
import com.bank.cutplan.infrastructure.audit.persistence.MyBatisAuditLogRepository;
import com.bank.cutplan.infrastructure.audit.persistence.MyBatisAuditPartitionRepository;
import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanCalendarRepository;
import com.bank.cutplan.infrastructure.plan.persistence.PlanCalendarMapper;
import com.bank.cutplan.infrastructure.schedule.persistence.BaselineMapper;
import com.bank.cutplan.infrastructure.schedule.persistence.ChangeSetMapper;
import com.bank.cutplan.infrastructure.schedule.persistence.MyBatisBaselineRepository;
import com.bank.cutplan.infrastructure.schedule.persistence.MyBatisChangeSetRepository;
import com.bank.cutplan.infrastructure.schedule.preview.RedisPreviewStore;
import com.bank.cutplan.infrastructure.schedule.preview.ResilientPreviewStore;
import com.bank.cutplan.infrastructure.task.persistence.DependencyMapper;
import com.bank.cutplan.infrastructure.task.persistence.MyBatisDependencyRepository;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.model.SchedulePreview;
import com.bank.cutplan.schedule.domain.model.UndoTicket;
import com.bank.cutplan.schedule.domain.repository.BaselineRepository;
import com.bank.cutplan.schedule.domain.repository.BaselineSnapshotReader;
import com.bank.cutplan.schedule.domain.repository.BaselineSnapshotWriter;
import com.bank.cutplan.schedule.domain.service.BaselineDiffCalculator;
import com.bank.cutplan.schedule.domain.repository.ChangeSetRepository;
import com.bank.cutplan.schedule.domain.repository.PreviewStore;
import com.bank.cutplan.shared.audit.AuditContext;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.shared.audit.AuditPartitionRepository;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.time.Duration;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 组合根：排程与变更集相关的装配（T-S2-08 / T-S2-09）。
 *
 * <p>预览令牌存 Redis（设计 §5.6.1）：令牌 5 分钟过期、取即删防重放。
 * 之所以不落数据库：预览是高频、短命的中间态，落库会让变更表被「还没确认的草稿」
 * 淹没，审计链也就废了。
 */
@Configuration
@MapperScan({
    "com.bank.cutplan.infrastructure.schedule.persistence",
    "com.bank.cutplan.infrastructure.audit.persistence"
})
public class ScheduleWiring {

    @Bean
    public PlanCalendarRepository planCalendarRepository(PlanCalendarMapper mapper) {
        return new MyBatisPlanCalendarRepository(mapper);
    }

    @Bean
    public DependencyRepository dependencyRepository(DependencyMapper mapper) {
        return new MyBatisDependencyRepository(mapper);
    }

    @Bean
    public ChangeSetRepository changeSetRepository(ChangeSetMapper mapper) {
        return new MyBatisChangeSetRepository(mapper);
    }

    @Bean
    public PreviewStore<SchedulePreview> reschedulePreviewStore(StringRedisTemplate redis) {
        return new ResilientPreviewStore<>(RedisPreviewStore.of(redis, SchedulePreview.class));
    }

    @Bean
    public PreviewStore<UndoTicket> undoPreviewStore(StringRedisTemplate redis) {
        return new ResilientPreviewStore<>(RedisPreviewStore.of(redis, UndoTicket.class));
    }

    @Bean
    public AuditLogRepository auditLogRepository(AuditLogMapper mapper, AuditContext auditContext) {
        return new MyBatisAuditLogRepository(mapper, auditContext);
    }

    /**
     * 审计分区维护（T-S4-07）。
     *
     * <p>审计表按月分区且没有默认分区，分区缺失会让审计写入整体失败，
     * 进而把同事务的业务一起回滚——所以分区必须提前建。
     */
    @Bean
    public AuditPartitionRepository auditPartitionRepository(AuditPartitionMapper mapper) {
        return new MyBatisAuditPartitionRepository(mapper);
    }

    @Bean
    public TopoOrderCache topoOrderCache() {
        return new TopoOrderCache();
    }

    @Bean
    public BaselineRepository baselineRepository(BaselineMapper mapper) {
        return new MyBatisBaselineRepository(mapper);
    }

    @Bean
    public BaselineService baselineService(BaselineRepository baselineRepo,
                                           TaskRepository taskRepo,
                                           AuditLogRepository auditLog,
                                           BaselineSnapshotWriter snapshotWriter) {
        return new BaselineService(baselineRepo, taskRepo, auditLog, snapshotWriter);
    }

    @Bean
    public BaselineDiffService baselineDiffService(BaselineRepository baselineRepo,
                                                   BaselineSnapshotReader snapshotReader,
                                                   TaskRepository taskRepo,
                                                   DependencyRepository depRepo) {
        return new BaselineDiffService(baselineRepo, snapshotReader, taskRepo, depRepo,
            new BaselineDiffCalculator());
    }

    @Bean
    public ReschedulePorts reschedulePorts(TaskRepository taskRepo,
                                           DependencyRepository depRepo,
                                           PlanRepository planRepo,
                                           PlanCalendarRepository calendarRepo,
                                           ChangeSetRepository changeSetRepo,
                                           AuditLogRepository auditLog,
                                           PreviewStore<SchedulePreview> previewStore) {
        return new ReschedulePorts(taskRepo, depRepo, planRepo, calendarRepo, changeSetRepo,
            auditLog, previewStore);
    }

    @Bean
    public ScheduleMetricsRecorder scheduleMetricsRecorder() {
        return new ScheduleMetricsRecorder();
    }

    @Bean
    public RescheduleService rescheduleService(ReschedulePorts ports,
                                               TopoOrderCache topoCache,
                                               ScheduleMetricsRecorder metricsRecorder,
                                               @Value("${cutplan.schedule.preview-ttl-seconds:300}")
                                               long previewTtlSeconds) {
        return new RescheduleService(ports, topoCache, metricsRecorder,
            Duration.ofSeconds(previewTtlSeconds));
    }

    @Bean
    public DerivedFieldRefresher derivedFieldRefresher(TaskRepository taskRepo,
                                                       DependencyRepository depRepo,
                                                       PlanRepository planRepo,
                                                       PlanCalendarRepository calendarRepo) {
        return new DerivedFieldRefresher(taskRepo, depRepo, planRepo, calendarRepo);
    }

    @Bean
    public UndoService undoService(ChangeSetRepository changeSetRepo,
                                   TaskRepository taskRepo,
                                   PreviewStore<UndoTicket> undoPreviewStore,
                                   AuditLogRepository auditLog,
                                   DerivedFieldRefresher derivedFieldRefresher,
                                   @Value("${cutplan.undo.max-steps:20}") int maxSteps,
                                   @Value("${cutplan.undo.preview-ttl-seconds:180}")
                                   long previewTtlSeconds) {
        return new UndoService(changeSetRepo, taskRepo, undoPreviewStore, auditLog,
            derivedFieldRefresher, maxSteps, Duration.ofSeconds(previewTtlSeconds));
    }
}
