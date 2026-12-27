package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.formula.FormulaAggregateService;
import com.bank.cutplan.application.formula.FormulaColumnService;
import com.bank.cutplan.application.formula.FormulaEvaluationService;
import com.bank.cutplan.application.formula.FormulaValueCache;
import com.bank.cutplan.formula.domain.repository.FormulaColumnRepository;
import com.bank.cutplan.formula.domain.service.FormulaParser;
import com.bank.cutplan.infrastructure.formula.persistence.FormulaColumnMapper;
import com.bank.cutplan.infrastructure.formula.persistence.MyBatisFormulaColumnRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 组合根：公式列装配（T-S5-02）。
 *
 * <p>解析器与求值器都是无状态纯函数式对象，直接 new：
 * 它们不持有连接、不读配置，注册成 bean 只是让调用方多一次依赖注入，
 * 换不来任何生命周期收益。
 */
@Configuration
@MapperScan("com.bank.cutplan.infrastructure.formula.persistence")
public class FormulaWiring {

    @Bean
    public FormulaColumnRepository formulaColumnRepository(FormulaColumnMapper mapper) {
        return new MyBatisFormulaColumnRepository(mapper);
    }

    @Bean
    public FormulaValueCache formulaValueCache() {
        return new FormulaValueCache();
    }

    @Bean
    public FormulaColumnService formulaColumnService(FormulaColumnRepository repository,
                                                     PlanRepository planRepository) {
        return new FormulaColumnService(repository, planRepository);
    }

    @Bean
    public FormulaEvaluationService formulaEvaluationService(
        FormulaColumnRepository repository, TaskRepository taskRepository,
        FormulaValueCache cache) {
        return new FormulaEvaluationService(repository, taskRepository, cache);
    }

    @Bean
    public FormulaAggregateService formulaAggregateService(
        FormulaEvaluationService evaluationService) {
        return new FormulaAggregateService(evaluationService);
    }
}
