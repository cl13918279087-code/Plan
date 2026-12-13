package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.schedule.RescheduleService;
import com.bank.cutplan.application.schedule.TopoOrderCache;
import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanCalendarRepository;
import com.bank.cutplan.infrastructure.plan.persistence.PlanCalendarMapper;
import com.bank.cutplan.infrastructure.schedule.persistence.ChangeSetMapper;
import com.bank.cutplan.infrastructure.schedule.persistence.MyBatisChangeSetRepository;
import com.bank.cutplan.infrastructure.schedule.preview.RedisPreviewStore;
import com.bank.cutplan.infrastructure.task.persistence.DependencyMapper;
import com.bank.cutplan.infrastructure.task.persistence.MyBatisDependencyRepository;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.repository.ChangeSetRepository;
import com.bank.cutplan.schedule.domain.repository.PreviewStore;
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
@MapperScan("com.bank.cutplan.infrastructure.schedule.persistence")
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
    public PreviewStore previewStore(StringRedisTemplate redis) {
        return new RedisPreviewStore(redis);
    }

    @Bean
    public TopoOrderCache topoOrderCache() {
        return new TopoOrderCache();
    }

    @Bean
    public RescheduleService rescheduleService(TaskRepository taskRepo,
                                               DependencyRepository depRepo,
                                               PlanRepository planRepo,
                                               PlanCalendarRepository calendarRepo,
                                               PreviewStore previewStore,
                                               TopoOrderCache topoCache,
                                               @Value("${cutplan.schedule.preview-ttl-seconds:300}")
                                               long previewTtlSeconds) {
        return new RescheduleService(taskRepo, depRepo, planRepo, calendarRepo, previewStore,
            topoCache, Duration.ofSeconds(previewTtlSeconds));
    }
}
