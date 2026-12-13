package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.gantt.GanttQueryService;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 组合根：甘特取数相关装配（T-S3-06 补齐 A-14）。
 *
 * <p>A-14 在原实施清单里没有对应的后端任务，但前端甘特没有它就画不出依赖线——
 * 这是规划遗漏，这里补上。
 */
@Configuration
public class GanttWiring {

    @Bean
    public GanttQueryService ganttQueryService(TaskRepository taskRepo,
                                               DependencyRepository depRepo,
                                               PlanRepository planRepo) {
        return new GanttQueryService(taskRepo, depRepo, planRepo);
    }
}
