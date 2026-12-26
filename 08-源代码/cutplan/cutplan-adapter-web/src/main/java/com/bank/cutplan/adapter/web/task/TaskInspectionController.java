package com.bank.cutplan.adapter.web.task;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.application.task.TaskInspectionService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 任务检查器接口（需求 V2.0 · 4.15，切片 S-08b）。
 *
 * <p>单独成类而不是塞进 {@code TaskController}：检查器是只读解释接口，与任务增删改
 * 不共用任何依赖；塞进去会让那个已经很宽的控制器再多一个构造参数，四个既有测试类
 * 都要跟着改（本片改动文件数上限 6）。
 */
@RestController
@RequestMapping("/api/v1")
public class TaskInspectionController {

    private final TaskInspectionService inspectionService;

    public TaskInspectionController(TaskInspectionService inspectionService) {
        this.inspectionService = inspectionService;
    }

    /** 「这个任务为什么排在这里」：五类驱动因素 + 每条反事实提前量 + 整体推后来源。 */
    @GetMapping("/plans/{planId}/tasks/{taskPk}/inspection")
    public ApiResponse<TaskInspectionService.InspectionView> inspect(@PathVariable Long planId,
                                                                   @PathVariable Long taskPk) {
        return ApiResponse.ok(inspectionService.inspectView(planId, taskPk), TraceIdFilter.current());
    }
}
