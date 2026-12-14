package com.bank.cutplan.io.domain.repository;

import com.bank.cutplan.io.domain.model.ExportTemplate;
import java.util.List;
import java.util.Optional;

/**
 * 导出模板仓储端口（T-S4-01）。
 *
 * <p>模板本身是只增的：用户改模板就是传一份新的（指纹会变），
 * 旧模板留着当历史凭证，所以这里没有 update 与 delete。
 */
public interface ExportTemplateRepository {

    /** 保存（新建或按主键回填）。 */
    ExportTemplate save(ExportTemplate template);

    /** 按主键取。 */
    Optional<ExportTemplate> findById(long id);

    /**
     * 列某个计划的模板。
     *
     * @param planId 计划 id；null 表示只列全局模板
     */
    List<ExportTemplate> findByPlan(Long planId);
}
