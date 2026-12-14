package com.bank.cutplan.infrastructure.io.persistence;

import com.bank.cutplan.io.domain.model.ExportTemplate;
import com.bank.cutplan.io.domain.repository.ExportTemplateRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * 导出模板仓储的 MyBatis 实现（T-S4-01）。
 */
@Repository
public class MyBatisExportTemplateRepository implements ExportTemplateRepository {

    private final ExportTemplateMapper mapper;

    public MyBatisExportTemplateRepository(ExportTemplateMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public ExportTemplate save(ExportTemplate template) {
        ExportTemplateMapper.ExportTemplateRow row =
            ExportTemplateMapper.ExportTemplateRow.of(template);
        mapper.insert(row);
        return row.toDomain();
    }

    @Override
    public Optional<ExportTemplate> findById(long id) {
        return Optional.ofNullable(mapper.findById(id))
            .map(ExportTemplateMapper.ExportTemplateRow::toDomain);
    }

    @Override
    public List<ExportTemplate> findByPlan(Long planId) {
        List<ExportTemplateMapper.ExportTemplateRow> rows =
            planId == null ? mapper.findGlobal() : mapper.findByPlan(planId);
        return rows.stream().map(ExportTemplateMapper.ExportTemplateRow::toDomain).toList();
    }
}
