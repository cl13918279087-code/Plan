package com.bank.cutplan.infrastructure.excel;

import com.bank.cutplan.io.domain.model.ExportColumn;
import com.bank.cutplan.io.domain.model.ExportTemplate;
import com.bank.cutplan.io.domain.repository.ExportTemplateRepository;
import com.bank.cutplan.io.domain.repository.ObjectStorage;
import com.bank.cutplan.io.domain.repository.PlanExporter;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.util.List;
import java.util.Map;

/**
 * 计划导出的默认实现（T-S4-03）。
 *
 * <p>用 {@link PlanExporter} 端口把 POI 关在基础设施层里：
 * 用例层只需要知道「导出完了没有、文件在哪」。
 */
public class DefaultPlanExporter implements PlanExporter {

    /** 标准列的中文表头（顺序即列顺序）。 */
    private static final Map<String, String> HEADERS = Map.of(
        "task_id", "编号",
        "wbs_code", "WBS",
        "name", "名称",
        "plan_start", "计划开始",
        "plan_finish", "计划结束",
        "duration_minutes", "工期(分钟)",
        "progress", "进度(%)");

    private final TaskRepository taskRepository;
    private final ExportTemplateRepository templateRepository;
    private final ObjectStorage objectStorage;
    private final PoiTemplateRenderer renderer;

    public DefaultPlanExporter(TaskRepository taskRepository,
                               ExportTemplateRepository templateRepository,
                               ObjectStorage objectStorage, PoiTemplateRenderer renderer) {
        this.taskRepository = taskRepository;
        this.templateRepository = templateRepository;
        this.objectStorage = objectStorage;
        this.renderer = renderer;
    }

    @Override
    public ExportResult export(long planId, Long templateId) {
        List<Task> tasks = taskRepository.findByPlan(planId);
        List<ExportColumn> columns = PlanExportData.columns();

        byte[] templateBytes;
        String anchorCell;
        int headerRow;
        if (templateId == null) {
            templateBytes = DefaultTemplateFactory.build(headerTexts(columns));
            anchorCell = DefaultTemplateFactory.ANCHOR_CELL;
            headerRow = DefaultTemplateFactory.HEADER_ROW;
        } else {
            ExportTemplate template = templateRepository.findById(templateId)
                .orElseThrow(() -> ExportTemplate.notFound(templateId));
            templateBytes = objectStorage.get(template.fileToken());
            anchorCell = template.anchorCell();
            headerRow = template.headerRow();
        }

        RenderRequest request = new RenderRequest(templateBytes, anchorCell, headerRow, columns,
            PlanExportData.rows(tasks));
        byte[] content = renderer.render(request);
        String key = "exports/" + planId + "/" + System.currentTimeMillis() + ".xlsx";
        String fileToken = objectStorage.put(key, content);
        return new ExportResult(fileToken, tasks.size());
    }

    private static String[] headerTexts(List<ExportColumn> columns) {
        String[] headers = new String[columns.size()];
        for (int i = 0; i < columns.size(); i++) {
            String field = columns.get(i).field();
            headers[i] = HEADERS.getOrDefault(field, field);
        }
        return headers;
    }
}
