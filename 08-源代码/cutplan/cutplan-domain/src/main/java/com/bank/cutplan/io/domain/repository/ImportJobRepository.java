package com.bank.cutplan.io.domain.repository;

import com.bank.cutplan.io.domain.model.ImportJob;
import java.util.Optional;

/**
 * 导入任务仓储端口（T-S4-04）。
 */
public interface ImportJobRepository {

    /** 保存（新建或按主键回填）。 */
    ImportJob save(ImportJob job);

    /** 按主键取。 */
    Optional<ImportJob> findById(long id);
}
