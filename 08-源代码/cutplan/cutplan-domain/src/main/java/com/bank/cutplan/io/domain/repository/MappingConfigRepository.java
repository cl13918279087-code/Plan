package com.bank.cutplan.io.domain.repository;

import com.bank.cutplan.io.domain.model.MappingConfig;
import java.util.List;
import java.util.Optional;

/**
 * 字段映射配置仓储端口（T-S4-01）。
 *
 * <p>同样只增：映射是一次次「重新配」出来的，旧配置留着才能回答
 * 「上周导出的那份文件当时用的什么映射」。
 */
public interface MappingConfigRepository {

    /** 保存（新建或按主键回填）。 */
    MappingConfig save(MappingConfig config);

    /** 取某个模板的全部映射配置（按创建时间倒序，最新的在前）。 */
    List<MappingConfig> findByTemplate(long templateId);

    /**
     * 取某个模板在指定指纹下配置的映射。
     *
     * <p>「指定指纹」是关键：模板改过之后，旧指纹下的映射不再适用，
     * 调用方靠这个方法只拿到当前版本可用的映射。
     */
    Optional<MappingConfig> findByTemplateAndFingerprint(long templateId, String fingerprint);
}
