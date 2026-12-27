package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.plan.InstantiationPorts;
import com.bank.cutplan.application.plan.PlanTemplateInstantiationService;
import com.bank.cutplan.application.plan.PlanTemplateService;
import com.bank.cutplan.application.plan.TemplatePlanCreationService;
import com.bank.cutplan.application.plan.TemplateSources;
import com.bank.cutplan.meta.domain.repository.CustomFieldRepository;
import com.bank.cutplan.plan.domain.TemplateStructureCodec;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.plan.domain.repository.PlanTemplateRepository;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import com.bank.cutplan.task.domain.service.TaskIdGenerator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 组合根：计划模板装配（需求 4.22，S-20b2 / S-20b2c）。
 *
 * <p>成员仓储来自 {@code ImportWiring}、自定义字段仓储来自 {@code MetaWiring}，
 * 这里只按端口注入，不重复注册。
 *
 * <p>仓储与编解码实现（{@code MyBatisPlanTemplateRepository}、{@code JacksonTemplateStructureCodec}）
 * 都是 {@code @Component}，由组件扫描装配，这里<b>不再注册同名 bean</b>：
 * 两处都注册会出现两个候选，上下文启动直接失败（S-18c 已踩过一次）。
 */
@Configuration
public class PlanTemplateWiring {

    @Bean
    public TemplateSources templateSources(PlanRepository planRepository,
                                           TaskRepository taskRepository,
                                           DependencyRepository dependencyRepository,
                                           PlanCalendarRepository calendarRepository,
                                           PlanMemberRepository memberRepository,
                                           CustomFieldRepository customFieldRepository) {
        return new TemplateSources(planRepository, taskRepository, dependencyRepository,
            calendarRepository, memberRepository, customFieldRepository);
    }

    @Bean
    public PlanTemplateService planTemplateService(TemplateSources templateSources,
                                                   PlanTemplateRepository templateRepository,
                                                   TemplateStructureCodec codec) {
        return new PlanTemplateService(templateSources, templateRepository, codec);
    }

    /** S-20b3b2b1：模板实例化第一段（计划 + 默认日历落库 + 任务时间窗推算）；
     * S-20b3b2b2 增任务树落库所需的仓储与取号器（TaskIdGenerator 由 TaskWiring 提供）；
     * S-20b3b2b3b 的依赖边/成员/字段三个写端口从 {@code templateSources} 现成端口取，
     * 不重复注册仓储 bean（避免与组件扫描撞名）。 */
    @Bean
    public PlanTemplateInstantiationService planTemplateInstantiationService(
        PlanTemplateRepository templateRepository, TemplateStructureCodec codec,
        PlanRepository planRepository, PlanCalendarRepository calendarRepository,
        TaskRepository taskRepository, TaskIdGenerator taskIdGenerator,
        TemplateSources templateSources) {
        return new PlanTemplateInstantiationService(templateRepository, codec, planRepository,
            calendarRepository, taskRepository, taskIdGenerator,
            new InstantiationPorts(templateSources.dependencies(), templateSources.members(),
                templateSources.fields()));
    }

    /**
     * S-20b3b2b3c：整链实例化入口（独立 bean，Spring 代理才管得住三段同事务）。
     *
     * <p>刻意不在控制器里直接调 {@code planTemplateInstantiationService} 三次：
     * 那样三段各开各的事务，第二段失败时第一段已提交，库里留下没有任务行的半成品计划。
     */
    @Bean
    public TemplatePlanCreationService templatePlanCreationService(
        PlanTemplateInstantiationService planTemplateInstantiationService) {
        return new TemplatePlanCreationService(planTemplateInstantiationService);
    }
}