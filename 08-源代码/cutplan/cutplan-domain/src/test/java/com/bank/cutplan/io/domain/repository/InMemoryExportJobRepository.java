package com.bank.cutplan.io.domain.repository;

import com.bank.cutplan.io.domain.model.ExportJob;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 内存版导出任务仓储（测试替身）。
 */
public class InMemoryExportJobRepository implements ExportJobRepository {

    private final Map<Long, ExportJob> jobs = new LinkedHashMap<>();
    private long seq;

    @Override
    public ExportJob save(ExportJob job) {
        ExportJob stored = job;
        if (job.id() == null) {
            long id = ++seq;
            stored = ExportJob.restore(id, job.request(), job.state(), job.created());
        }
        jobs.put(stored.id(), stored);
        return stored;
    }

    @Override
    public Optional<ExportJob> findById(long id) {
        return Optional.ofNullable(jobs.get(id));
    }
}
