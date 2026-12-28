package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.plan.PlanViewService;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.plan.domain.repository.PlanViewRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 组合根：我的视图装配（需求 4.17.4，S-30c2）。
 *
 * <p>{@code PlanViewMapper} 的包扫描由 {@code TaskWiring} 的 {@code @MapperScan} 负责；
 * 仓储实现 {@code MyBatisPlanViewRepository} 是 {@code @Component}，由组件扫描装配，
 * 这里<b>不再注册同名 bean</b>——两处注册会出现两个候选，上下文启动直接失败（S-18c 踩过）。
 */
@Configuration
public class PlanViewWiring {

    @Bean
    public PlanViewService planViewService(PlanViewRepository repository,
                                           PlanRepository planRepository) {
        return new PlanViewService(repository, planRepository);
    }
}
