package com.bank.cutplan.io.domain.repository;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.util.List;

/**
 * 计划 PDF 导出端口（需求 4.21.3）。
 *
 * <p>与 {@link PlanExporter}（Excel）同样的理由：渲染是基础设施的事，
 * 用例层不该看见 PDFBox、字体、分页这些细节（ArchUnit L2 也不允许
 * application 依赖 infrastructure）。
 *
 * <p>与 Excel 的差别是**同步**：这份 PDF 只含甘特视图（单份计划、几十到几千行），
 * 渲染在百毫秒级，不需要建导出任务 + 后台 worker 那一套；
 * 一旦行数上到 10 万，这里就要改回异步（与 4.21.3「服务端渲染」不冲突）。
 */
public interface PlanPdfExporter {

    /**
     * 渲染计划甘特 PDF。
     *
     * @param plan    计划（取名称/编号做标题）
     * @param tasks   计划下全部任务（实现方自行过滤：非活动、未排期不出行）
     * @param derived 排程派生字段（关键路径标记），按主键对应；可为空表
     * @return PDF 字节
     */
    byte[] exportPdf(Plan plan, List<Task> tasks, List<TaskRepository.ScheduleDerived> derived);
}