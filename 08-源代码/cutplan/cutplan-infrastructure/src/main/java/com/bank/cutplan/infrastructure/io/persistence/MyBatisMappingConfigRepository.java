package com.bank.cutplan.infrastructure.io.persistence;

import com.bank.cutplan.io.domain.model.MappingConfig;
import com.bank.cutplan.io.domain.repository.MappingConfigRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * 字段映射配置仓储的 MyBatis 实现（T-S4-01）。
 */
@Repository
public class MyBatisMappingConfigRepository implements MappingConfigRepository {

    private final MappingConfigMapper mapper;

    public MyBatisMappingConfigRepository(MappingConfigMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public MappingConfig save(MappingConfig config) {
        MappingConfigMapper.MappingConfigRow row = MappingConfigMapper.MappingConfigRow.of(config);
        mapper.insert(row);
        return row.toDomain();
    }

    @Override
    public List<MappingConfig> findByTemplate(long templateId) {
        return mapper.findByTemplate(templateId).stream()
            .map(MappingConfigMapper.MappingConfigRow::toDomain)
            .toList();
    }

    @Override
    public Optional<MappingConfig> findByTemplateAndFingerprint(long templateId,
                                                                 String fingerprint) {
        return Optional.ofNullable(mapper.findByTemplateAndFingerprint(templateId, fingerprint))
            .map(MappingConfigMapper.MappingConfigRow::toDomain);
    }
}
