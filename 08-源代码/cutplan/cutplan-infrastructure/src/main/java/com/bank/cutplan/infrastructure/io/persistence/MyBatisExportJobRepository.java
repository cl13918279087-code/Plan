package com.bank.cutplan.infrastructure.io.persistence;

import com.bank.cutplan.io.domain.model.ExportJob;
import com.bank.cutplan.io.domain.repository.ExportJobRepository;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * 导出任务仓储的 MyBatis 实现（T-S4-03）。
 *
 * <p>状态推进用条件更新：{@code WHERE id = ? AND status = <合法原状态>}。
 * 原状态由目标状态推导（PENDING→RENDERING、RENDERING→终态），
 * 所以「别人已经推进过」时受影响行数为 0，这次推进被忽略——
 * 重复执行同一次推进是安全的（幂等），但状态被跳过是危险的，条件正好挡住后者。
 */
@Repository
public class MyBatisExportJobRepository implements ExportJobRepository {

    private final ExportJobMapper mapper;

    public MyBatisExportJobRepository(ExportJobMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public ExportJob save(ExportJob job) {
        ExportJobMapper.ExportJobRow row = ExportJobMapper.ExportJobRow.of(job);
        String fromStatus = fromStatusOf(row.status);
        if (fromStatus == null) {
            mapper.insert(row);
            return row.toDomain();
        }
        mapper.updateState(row.id, fromStatus, row.status, row.fileToken, row.totalRows,
            row.errorMessage, row.finishedAt);
        return row.toDomain();
    }

    @Override
    public Optional<ExportJob> findById(long id) {
        return Optional.ofNullable(mapper.findById(id))
            .map(ExportJobMapper.ExportJobRow::toDomain);
    }

    /**
     * 目标状态对应的合法原状态；null 表示这是新建（PENDING 只在建任务时出现）。
     */
    private static String fromStatusOf(String targetStatus) {
        return switch (targetStatus) {
            case "RENDERING" -> "PENDING";
            case "SUCCEEDED", "FAILED" -> "RENDERING";
            default -> null;
        };
    }
}
