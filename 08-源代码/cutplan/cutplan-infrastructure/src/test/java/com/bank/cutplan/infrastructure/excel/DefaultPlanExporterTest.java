package com.bank.cutplan.infrastructure.excel;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.io.domain.repository.ExportTemplateRepository;
import com.bank.cutplan.io.domain.repository.PlanExporter;
import com.bank.cutplan.infrastructure.io.persistence.LocalObjectStorage;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 计划导出端到端（T-S4-03）。
 *
 * <p>盯住「导出的编号还是编号」：编号列必须以文本落地，
 * 否则 Excel 里 000001 变成 1，业务方对不上系统里的号。
 */
class DefaultPlanExporterTest {

    private static final long PLAN_ID = 1024L;

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("导出计划：文件落盘、行数正确、编号按文本写")
    void exportsPlanToFile() throws Exception {
        InMemoryTaskRepository taskRepository = new InMemoryTaskRepository();
        taskRepository.save(task(1L, "割接窗口准备"));
        taskRepository.save(task(2L, "核心系统切换"));
        taskRepository.save(task(3L, "业务验证"));

        LocalObjectStorage storage = new LocalObjectStorage(tempDir.toString());
        PlanExporter exporter = new DefaultPlanExporter(taskRepository,
            emptyTemplateRepository(), storage, new PoiTemplateRenderer());

        PlanExporter.ExportResult result = exporter.export(PLAN_ID, null);

        assertThat(result.totalRows()).isEqualTo(3);
        assertThat(result.fileToken()).startsWith("exports/" + PLAN_ID + "/");
        assertThat(Files.exists(tempDir.resolve(result.fileToken()))).isTrue();

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(
                Files.readAllBytes(tempDir.resolve(result.fileToken()))))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(4).getCell(0).getCellType().name()).isEqualTo("STRING");
            assertThat(sheet.getRow(4).getCell(0).getStringCellValue()).isEqualTo("000002");
            assertThat(sheet.getRow(5).getCell(0).getStringCellValue()).isEqualTo("000003");
            assertThat(sheet.getRow(5).getCell(2).getStringCellValue()).isEqualTo("核心系统切换");
            assertThat(sheet.getRow(6).getCell(2).getStringCellValue()).isEqualTo("业务验证");
            // 表头行保持模板原样
            assertThat(sheet.getRow(3).getCell(0).getStringCellValue()).isEqualTo("编号");
        }
    }

    @Test
    @DisplayName("计划没有任务时也导出一份只有表头的文件")
    void exportsEmptyPlan() {
        LocalObjectStorage storage = new LocalObjectStorage(tempDir.toString());
        PlanExporter exporter = new DefaultPlanExporter(new InMemoryTaskRepository(),
            emptyTemplateRepository(), storage, new PoiTemplateRenderer());

        PlanExporter.ExportResult result = exporter.export(PLAN_ID, null);

        assertThat(result.totalRows()).isZero();
        assertThat(result.fileToken()).isNotBlank();
    }

    @Test
    @DisplayName("未排期的任务导出时时间列留空，不让整份导出失败")
    void exportsUnscheduledTask() throws Exception {
        InMemoryTaskRepository taskRepository = new InMemoryTaskRepository();
        // 导入新建的任务就是这种形态：有编号、有 WBS，但还没有时间
        Task unscheduled = Task.create(PLAN_ID, TaskId.ofSequence(9), "待排期任务", null,
            WbsCode.root(1), 1);
        unscheduled.restoreIdentity(9L, 0);
        taskRepository.save(unscheduled);

        LocalObjectStorage storage = new LocalObjectStorage(tempDir.toString());
        PlanExporter exporter = new DefaultPlanExporter(taskRepository,
            emptyTemplateRepository(), storage, new PoiTemplateRenderer());

        PlanExporter.ExportResult result = exporter.export(PLAN_ID, null);

        assertThat(result.totalRows()).isEqualTo(1);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(
                Files.readAllBytes(tempDir.resolve(result.fileToken()))))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(4).getCell(0).getStringCellValue()).isEqualTo("000009");
            // 时间列留空：未排期任务本来就没有时间，用空白表达不存在
            var startCell = sheet.getRow(4).getCell(3);
            assertThat(startCell == null || startCell.getCellType().name().equals("BLANK")).isTrue();
        }
    }

    private static ExportTemplateRepository emptyTemplateRepository() {
        return new ExportTemplateRepository() {
            @Override
            public com.bank.cutplan.io.domain.model.ExportTemplate save(
                com.bank.cutplan.io.domain.model.ExportTemplate template) {
                return template;
            }

            @Override
            public java.util.Optional<com.bank.cutplan.io.domain.model.ExportTemplate> findById(
                long id) {
                return java.util.Optional.empty();
            }

            @Override
            public List<com.bank.cutplan.io.domain.model.ExportTemplate> findByPlan(Long planId) {
                return List.of();
            }
        };
    }

    private static Task task(long pk, String name) {
        Task task = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), name, null,
            WbsCode.root((int) pk), (int) pk);
        task.restoreIdentity(pk, 0);
        task.changeTime(TimeRange.of(Instant.parse("2026-12-14T00:00:00Z"),
            Instant.parse("2026-12-15T00:00:00Z")), ChangeCause.MANUAL, true);
        return task;
    }
}
