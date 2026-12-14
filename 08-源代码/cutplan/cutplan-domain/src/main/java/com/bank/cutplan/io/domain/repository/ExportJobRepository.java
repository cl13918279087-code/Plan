package com.bank.cutplan.io.domain.repository;

import com.bank.cutplan.io.domain.model.ExportJob;
import java.util.Optional;

/**
 * 导出任务仓储端口（T-S4-03）。
 */
public interface ExportJobRepository {

    /** 保存（新建或按主键回填）。 */
    ExportJob save(ExportJob job);

    /** 按主键取。 */
    Optional<ExportJob> findById(long id);
}
