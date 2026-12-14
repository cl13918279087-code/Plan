package com.bank.cutplan.infrastructure.io.persistence;

import com.bank.cutplan.io.domain.model.ImportJob;
import com.bank.cutplan.io.domain.model.ImportRowError;
import com.bank.cutplan.io.domain.model.ImportStatus;
import com.bank.cutplan.io.domain.model.ImportStrategy;
import com.bank.cutplan.io.domain.repository.ImportJobRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/**
 * 导入任务仓储实现（T-S4-04）。
 *
 * <p>行错误与 jsonb 的互转放在这一层：领域对象只认 {@link ImportRowError}，
 * JSON 长什么样是存储细节，改序列化不该牵动领域。
 */
public class MyBatisImportJobRepository implements ImportJobRepository {

    private static final TypeReference<List<ImportRowError>> ERROR_LIST =
        new TypeReference<>() { };

    private final ImportJobMapper mapper;
    private final ObjectMapper objectMapper;

    public MyBatisImportJobRepository(ImportJobMapper mapper, ObjectMapper objectMapper) {
        this.mapper = mapper;
        this.objectMapper = objectMapper;
    }

    @Override
    public ImportJob save(ImportJob job) {
        if (job.id() == null) {
            ImportJobMapper.ImportJobRow row = toRow(job);
            mapper.insert(row);
            return ImportJob.restore(row.id, job.request(), job.state(), job.created());
        }
        mapper.updateState(job.id(), job.status().name(), job.state().totalRows(),
            job.state().errorRows(), writeErrors(job.errors()), job.previewToken());
        return job;
    }

    @Override
    public Optional<ImportJob> findById(long id) {
        ImportJobMapper.ImportJobRow row = mapper.findById(id);
        return Optional.ofNullable(row == null ? null : toDomain(row));
    }

    private ImportJobMapper.ImportJobRow toRow(ImportJob job) {
        ImportJobMapper.ImportJobRow row = new ImportJobMapper.ImportJobRow();
        row.id = job.id();
        row.planId = job.planId();
        row.fileToken = job.fileToken();
        row.status = job.status().name();
        row.strategy = job.strategy().name();
        row.totalRows = job.state().totalRows();
        row.errorRows = job.state().errorRows();
        row.errors = writeErrors(job.errors());
        row.previewToken = job.previewToken();
        row.createdAt = job.created().at() == null
            ? null : job.created().at().atOffset(ZoneOffset.UTC);
        row.createdBy = job.created().by();
        return row;
    }

    private ImportJob toDomain(ImportJobMapper.ImportJobRow row) {
        ImportJob.Request request = new ImportJob.Request(row.planId, row.fileToken,
            ImportStrategy.valueOf(row.strategy));
        ImportJob.State state = new ImportJob.State(ImportStatus.valueOf(row.status),
            row.totalRows, row.errorRows, readErrors(row.errors), row.previewToken);
        ImportJob.Created created = new ImportJob.Created(
            row.createdAt == null ? null : row.createdAt.toInstant(), row.createdBy == null
                ? 0L : row.createdBy);
        return ImportJob.restore(row.id, request, state, created);
    }

    private String writeErrors(List<ImportRowError> errors) {
        try {
            return objectMapper.writeValueAsString(errors == null ? List.of() : errors);
        } catch (Exception e) {
            throw new IllegalStateException("导入行错误序列化失败", e);
        }
    }

    private List<ImportRowError> readErrors(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, ERROR_LIST);
        } catch (Exception e) {
            throw new IllegalStateException("导入行错误反序列化失败：" + json, e);
        }
    }
}
