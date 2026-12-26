package com.bank.cutplan.adapter.web.task;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.application.task.TaskPathService;
import com.bank.cutplan.schedule.domain.model.TaskPath;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 任务路径分析接口（需求 V2.0 · 4.16，切片 S-10b）。
 *
 * <p>与 {@link TaskInspectionController} 同样单独成类：只读解释接口，不共用任务增删改的依赖。
 * 响应体直接用领域快照 {@link TaskPath}（record，字段即 JSON 契约），不做二次转手，
 * 免得「领域加了字段、视图忘了跟」导致前端静默少一段链路。
 */
@RestController
@RequestMapping("/api/v1")
public class TaskPathController {

    private final TaskPathService pathService;

    public TaskPathController(TaskPathService pathService) {
        this.pathService = pathService;
    }

    /** 上下游链路 + 链内关键驱动路径（关键标记取自 4.13 同一次逆推）。 */
    @GetMapping("/plans/{planId}/tasks/{taskPk}/path")
    public ApiResponse<TaskPath> path(@PathVariable Long planId, @PathVariable Long taskPk) {
        return ApiResponse.ok(pathService.path(planId, taskPk), TraceIdFilter.current());
    }
}
