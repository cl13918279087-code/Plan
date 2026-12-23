package com.bank.cutplan.infrastructure.excel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.infrastructure.io.persistence.LocalObjectStorage;
import com.bank.cutplan.io.domain.model.ExportTemplate;
import com.bank.cutplan.io.domain.repository.ExportTemplateRepository;
import com.bank.cutplan.io.domain.repository.PlanExporter;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 指定模板的导出路（T-S4-03）。
 *
 * <p>盯住「模板不存在」这一支：它必须抛业务码 E30608，而不是悄悄退回内置模板——
 * 用户选了自家模板却拿到系统默认版式，是没人会当场发现的那种错。
 */
class DefaultPlanExporterTemplateTest {

    private static final long PLAN_ID = 2048L;

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("走指定模板：模板从对象存储取出后按模板锚点渲染")
    void exportsWithCustomTemplate() throws Exception {
        LocalObjectStorage storage = new LocalObjectStorage(tempDir.toString());
        String templateKey = storage.put("templates/9.xlsx", templateBytes());
        ExportTemplate template = ExportTemplate.restore(9L,
            new ExportTemplate.Descriptor("行内模板", null, templateKey, "A3", 2, "a".repeat(64)),
            new ExportTemplate.Created(Instant.parse("2026-12-01T00:00:00Z"), 7L));

        PlanExporter exporter = new DefaultPlanExporter(taskRepository(),
            repositoryReturning(template), storage, new PoiTemplateRenderer());

        PlanExporter.ExportResult result = exporter.export(PLAN_ID, 9L);

        assertThat(result.totalRows()).isEqualTo(1);
        assertThat(Files.exists(tempDir.resolve(result.fileToken()))).isTrue();
    }

    @Test
    @DisplayName("模板 id 查不到 → E30608，不静默退回内置模板")
    void missingTemplateFails() {
        LocalObjectStorage storage = new LocalObjectStorage(tempDir.toString());
        PlanExporter exporter = new DefaultPlanExporter(taskRepository(), repositoryReturning(null),
            storage, new PoiTemplateRenderer());

        assertThatThrownBy(() -> exporter.export(PLAN_ID, 404L))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("导出模板不存在");
        // 没有偷偷退回内置模板：一份文件都不该落盘
        assertThat(tempDir.resolve("exports")).doesNotExist();
    }

    private static InMemoryTaskRepository taskRepository() {
        InMemoryTaskRepository repository = new InMemoryTaskRepository();
        Task task = Task.create(PLAN_ID, TaskId.ofSequence(2), "核心系统切换", null,
            WbsCode.root(1), 1);
        task.restoreIdentity(1L, 0);
        task.changeTime(TimeRange.of(Instant.parse("2026-12-14T00:00:00Z"),
            Instant.parse("2026-12-15T00:00:00Z")), ChangeCause.MANUAL, true);
        repository.save(task);
        return repository;
    }

    private static ExportTemplateRepository repositoryReturning(ExportTemplate template) {
        return new ExportTemplateRepository() {
            @Override
            public ExportTemplate save(ExportTemplate value) {
                return value;
            }

            @Override
            public Optional<ExportTemplate> findById(long id) {
                return Optional.ofNullable(template);
            }

            @Override
            public List<ExportTemplate> findByPlan(Long planId) {
                return List.of();
            }
        };
    }

    /** 表头在第 2 行、数据从 A3 开始的极简模板。 */
    private static byte[] templateBytes() throws Exception {
        try (org.apache.poi.xssf.usermodel.XSSFWorkbook wb =
                 new org.apache.poi.xssf.usermodel.XSSFWorkbook();
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            org.apache.poi.ss.usermodel.Sheet sheet = wb.createSheet("投产分时");
            sheet.createRow(1).createCell(0).setCellValue("编号");
            sheet.createRow(2).createCell(0).setCellValue("");
            wb.write(out);
            return out.toByteArray();
        }
    }
}