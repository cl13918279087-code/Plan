package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.plan.PlanTemplateService;
import com.bank.cutplan.plan.domain.TemplateStructureCodec;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.plan.domain.repository.PlanTemplateRepository;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 组合根：计划模板装配（需求 4.22，S-20b2）。
 *
 * <p>仓储与编解码实现（{@code MyBatisPlanTemplateRepository}、{@code JacksonTemplateStructureCodec}）
 * 都是 {@code @Component}，由组件扫描装配，这里<b>不再注册同名 bean</b>：
 * 两处都注册会出现两个候选，上下文启动直接失败（S-18c 已踩过一次）。
 */
@Configuration
public class PlanTemplateWiring {

    @Bean
    public PlanTemplateService planTemplateService(PlanRepository planRepository,
                                                   TaskRepository taskRepository,
                                                   DependencyRepository dependencyRepository,
                                                   PlanCalendarRepository calendarRepository,
                                                   PlanTemplateRepository templateRepository,
                                                   TemplateStructureCodec codec) {
        return new PlanTemplateService(planRepository, taskRepository, dependencyRepository,
            calendarRepository, templateRepository, codec);
    }
}
