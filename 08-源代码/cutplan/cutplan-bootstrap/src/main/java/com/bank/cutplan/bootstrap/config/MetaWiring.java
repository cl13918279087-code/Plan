package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.meta.CustomFieldService;
import com.bank.cutplan.application.meta.CustomFieldValueService;
import com.bank.cutplan.formula.domain.repository.FormulaColumnRepository;
import com.bank.cutplan.meta.domain.repository.CustomFieldRepository;
import com.bank.cutplan.meta.domain.repository.TaskCustomValueRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 组合根：自定义字段装配（需求 4.19，S-18b/S-18c）。
 *
 * <p>{@code CustomFieldMapper} 的包扫描由 {@code TaskWiring} 的 {@code @MapperScan} 负责
 * （S-18b 已加），这里不重复声明——重复扫描会让同一个 Mapper 注册成多个 bean 候选。
 *
 * <p>仓储实现（{@code MyBatisCustomFieldRepository}）是 {@code @Component}，由组件扫描装配，
 * 这里**不再注册同名 bean**：两处都注册会让 {@code CustomFieldRepository} 出现两个候选，
 * 上下文启动直接失败（ApplicationContextLoadTest 抓到的就是这个）。
 */
@Configuration
public class MetaWiring {

    @Bean
    public CustomFieldService customFieldService(CustomFieldRepository repository,
                                                 PlanRepository planRepository,
                                                 FormulaColumnRepository formulaColumnRepository) {
        return new CustomFieldService(repository, planRepository, formulaColumnRepository);
    }

    /** 任务级取值服务（S-18c2）：校验用字段定义，审计写 audit_log。 */
    @Bean
    public CustomFieldValueService customFieldValueService(TaskCustomValueRepository valueRepository,
                                                          CustomFieldRepository fieldRepository,
                                                          TaskRepository taskRepository,
                                                          PlanRepository planRepository,
                                                          AuditLogRepository auditLog) {
        return new CustomFieldValueService(valueRepository, fieldRepository, taskRepository,
            planRepository, auditLog);
    }
}
