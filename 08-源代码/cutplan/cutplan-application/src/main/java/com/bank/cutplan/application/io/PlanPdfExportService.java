package com.bank.cutplan.application.io;

import com.bank.cutplan.io.domain.repository.PlanPdfExporter;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 甘特图 PDF 导出用例（需求 4.21.3）。
 *
 * <p>本类只做取数：计划 + 全部任务 + 关键路径派生字段，过滤与分页口径都交给端口实现
 * （渲染参数与排版是一体两面，拆开两边都要各存一份「哪些行该出现」的规则）。
 */
public class PlanPdfExportService {

    private final PlanRepository planRepository;
    private final TaskRepository taskRepository;
    private final PlanPdfExporter exporter;

    public PlanPdfExportService(PlanRepository planRepository, TaskRepository taskRepository,
                                PlanPdfExporter exporter) {
        this.planRepository = Objects.requireNonNull(planRepository, "planRepository");
        this.taskRepository = Objects.requireNonNull(taskRepository, "taskRepository");
        this.exporter = Objects.requireNonNull(exporter, "exporter");
    }

    /**
     * 导出计划甘特 PDF。
     *
     * @param planId 计划主键
     * @return PDF 字节
     */
    public byte[] export(long planId) {
        Plan plan = planRepository.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        List<Task> tasks = taskRepository.findByPlan(planId);
        List<Long> pks = new ArrayList<>(tasks.size());
        for (Task task : tasks) {
            pks.add(task.id());
        }
        List<TaskRepository.ScheduleDerived> derived = pks.isEmpty()
            ? List.of() : taskRepository.findScheduleDerived(pks);
        return exporter.exportPdf(plan, tasks, derived);
    }
}
