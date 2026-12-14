package com.bank.cutplan.io.domain.repository;

import com.bank.cutplan.io.domain.model.ImportJob;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 导入任务的内存仓储（测试替身）。
 */
public class InMemoryImportJobRepository implements ImportJobRepository {

    private final Map<Long, ImportJob> store = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();

    @Override
    public ImportJob save(ImportJob job) {
        if (job.id() == null) {
            long id = sequence.incrementAndGet();
            ImportJob saved = ImportJob.restore(id, job.request(), job.state(), job.created());
            store.put(id, saved);
            return saved;
        }
        store.put(job.id(), job);
        return job;
    }

    @Override
    public Optional<ImportJob> findById(long id) {
        return Optional.ofNullable(store.get(id));
    }
}
