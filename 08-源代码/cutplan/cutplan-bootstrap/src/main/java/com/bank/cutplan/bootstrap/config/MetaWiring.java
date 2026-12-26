package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.meta.CustomFieldService;
import com.bank.cutplan.formula.domain.repository.FormulaColumnRepository;
import com.bank.cutplan.meta.domain.repository.CustomFieldRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.infrastructure.meta.persistence.CustomFieldMapper;
import com.bank.cutplan.infrastructure.meta.persistence.MyBatisCustomFieldRepository;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 组合根：自定义字段装配（需求 4.19，S-18b/S-18c）。
 *
 * <p>{@code CustomFieldMapper} 所在包此前没有被任何 {@code @MapperScan} 覆盖（S-18b 只在
 * 真库 IT 里手工装配），这里补上扫描，否则 Spring 起得来但 SQL 语句没有绑定，
 * 第一个请求就会 500。
 */
@Configuration
@MapperScan("com.bank.cutplan.infrastructure.meta.persistence")
public class MetaWiring {

    @Bean
    public CustomFieldRepository customFieldRepository(CustomFieldMapper mapper) {
        return new MyBatisCustomFieldRepository(mapper);
    }

    @Bean
    public CustomFieldService customFieldService(CustomFieldRepository repository,
                                                 PlanRepository planRepository,
                                                 FormulaColumnRepository formulaColumnRepository) {
        return new CustomFieldService(repository, planRepository, formulaColumnRepository);
    }
}
