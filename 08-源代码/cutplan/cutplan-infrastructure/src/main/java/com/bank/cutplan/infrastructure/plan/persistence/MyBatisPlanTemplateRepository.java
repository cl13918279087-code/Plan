package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.plan.domain.PlanTemplate;
import com.bank.cutplan.plan.domain.repository.PlanTemplateRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 计划模板仓储的 MyBatis 实现（S-20a）。
 *
 * <p>写入口径：{@code structure} 以 JSON 文本整段写入 jsonb 列，读取同样拿文本，
 * 不在这里做结构化解析——解析器（任务树骨架/日历/成员/公式列）属 S-20b，
 * 仓储只负责「原样存、原样读」，避免同一份快照在两处被解释成不同形状。
 */
@Component
public class MyBatisPlanTemplateRepository implements PlanTemplateRepository {

    private final PlanTemplateMapper mapper;

    public MyBatisPlanTemplateRepository(PlanTemplateMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<PlanTemplate> findById(long id) {
        return Optional.ofNullable(mapper.findById(id)).map(MyBatisPlanTemplateRepository::toDomain);
    }

    @Override
    public Optional<PlanTemplate> findByKeyAndVersion(String templateKey, int version) {
        return Optional.ofNullable(mapper.findByKeyAndVersion(templateKey, version))
            .map(MyBatisPlanTemplateRepository::toDomain);
    }

    @Override
    public Optional<PlanTemplate> findLatest(String templateKey) {
        return Optional.ofNullable(mapper.findLatest(templateKey))
            .map(MyBatisPlanTemplateRepository::toDomain);
    }

    @Override
    public List<PlanTemplate> listLatest() {
        return mapper.listLatest().stream()
            .map(MyBatisPlanTemplateRepository::toDomain)
            .toList();
    }

    @Override
    public List<PlanTemplate> listByKey(String templateKey) {
        return mapper.listByKey(templateKey).stream()
            .map(MyBatisPlanTemplateRepository::toDomain)
            .toList();
    }

    @Override
    public int nextVersion(String templateKey) {
        return mapper.maxVersion(templateKey) + 1;
    }

    @Override
    public PlanTemplate insert(PlanTemplate template, long operatorId) {
        PlanTemplateMapper.PlanTemplateRow row = new PlanTemplateMapper.PlanTemplateRow();
        row.templateKey = template.templateKey();
        row.templateName = template.templateName();
        row.version = template.version();
        row.structure = template.structure();
        row.remark = template.remark();
        mapper.insert(row, operatorId);
        // 主键由 useGeneratedKeys 回填到 row；用返回值重建而不是原地改 domain 实例
        return template.withId(row.id);
    }

    @Override
    public int softDelete(long id, long operatorId) {
        return mapper.softDelete(id, operatorId);
    }

    private static PlanTemplate toDomain(PlanTemplateMapper.PlanTemplateRow row) {
        return PlanTemplate.restore(row.id, row.templateKey, row.templateName,
            row.version, row.structure, row.remark);
    }
}
