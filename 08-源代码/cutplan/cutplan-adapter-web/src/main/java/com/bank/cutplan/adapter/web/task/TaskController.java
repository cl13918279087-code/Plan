package com.bank.cutplan.adapter.web.task;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.adapter.web.ws.PlanEvent;
import com.bank.cutplan.adapter.web.ws.PlanEventBus;
import com.bank.cutplan.application.task.ActualTimeCommand;
import com.bank.cutplan.application.task.CreateTaskCommand;
import com.bank.cutplan.application.task.MoveTaskCommand;
import com.bank.cutplan.application.task.TaskCommandService;
import com.bank.cutplan.application.task.TaskPageQueryService;
import com.bank.cutplan.application.task.TaskQueryService;
import com.bank.cutplan.application.task.TaskStructureService;
import com.bank.cutplan.application.task.UpdateTaskCommand;
import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.query.TaskGroup;
import com.bank.cutplan.task.domain.query.TaskQueryCriteria;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 任务结构接口（T-S1-09：A-01 树查询 / A-02 新建 / A-03 更新 / A-04 删除；
 * T-S1-10：A-05 移动 / A-06 批量排序；T-S1-11：列表查询）。
 *
 * <p>控制器只做三件事：接参数、转命令、包响应。任何业务判断都不写在这里——
 * 一旦控制器里出现 if，同一规则就会在别的入口再写一遍，然后两边慢慢不一致。
 */
@RestController
@RequestMapping("/api/v1")
public class TaskController {

    private final TaskCommandService commandService;
    private final TaskQueryService queryService;
    private final TaskStructureService structureService;
    private final PlanEventBus eventBus;
    private final TaskPageQueryService pageQueryService;

    public TaskController(TaskCommandService commandService, TaskQueryService queryService,
                          TaskStructureService structureService, PlanEventBus eventBus,
                          TaskPageQueryService pageQueryService) {
        this.commandService = commandService;
        this.queryService = queryService;
        this.structureService = structureService;
        this.eventBus = eventBus;
        this.pageQueryService = pageQueryService;
    }

    /** A-01：取某父节点下的一层子任务；不传 parentPk 取顶级。 */
    @GetMapping("/plans/{planId}/tasks/tree")
    public ApiResponse<List<TaskQueryService.TaskNode>> tree(
        @PathVariable Long planId,
        @RequestParam(required = false) Long parentPk) {
        return ApiResponse.ok(queryService.children(planId, parentPk), TraceIdFilter.current());
    }

    /**
     * 列表查询：整棵树的扇平视图；不传筛选参数时按 WBS 顺序返回全量（旧行为）。
     *
     * <p>甘特取数与导出都走这里：它们要的是一排完整的行，不是一个点一次。
     * 传了筛选/排序/分页参数则走服务端分页查询（S-06c）；无参时 {@code page/size} 为 null，
     * {@code total/items} 与旧响应同名字同语义，旧客户端不受影响。
     */
    @GetMapping("/plans/{planId}/tasks")
    public ApiResponse<TaskPageQueryService.TaskPage> list(@PathVariable Long planId,
        @RequestParam Map<String, String> params) {
        if (!TaskListQueryParser.hasAny(params)) {
            TaskQueryService.TaskList all = queryService.list(planId);
            return ApiResponse.ok(new TaskPageQueryService.TaskPage(all.total(), null, null,
                all.items()), TraceIdFilter.current());
        }
        TaskQueryCriteria criteria = TaskListQueryParser.parse(params);
        // 先校验分组维度再取数：非法参数不该先打一次库再报错
        TaskListQueryParser.GroupSpec groupSpec = TaskListQueryParser.groupSpec(params);
        TaskPageQueryService.TaskPage page = pageQueryService.page(planId, criteria);
        if (groupSpec == null) {
            return ApiResponse.ok(page, TraceIdFilter.current());
        }
        // 小计与 total 同基数（筛选后的全部任务），分页只影响 items
        List<TaskGroup> groups = groupSpec.groupBy() == TaskGroup.GroupBy.CUSTOM_FIELD
            ? pageQueryService.groupsByCustomField(planId, criteria, groupSpec.fieldKey())
            : pageQueryService.groups(planId, criteria, groupSpec.groupBy());
        return ApiResponse.ok(new TaskPageQueryService.TaskPage(page.total(), page.page(),
            page.size(), page.items(), groups), TraceIdFilter.current());
    }

    /** 事件载荷里的 parentPk：空父节点按 0 表示「顶级」；载荷不收 null（PlanEvent 会拒）。 */
    private static long parentPkOf(Long parentPk) {
        return parentPk == null ? 0L : parentPk;
    }

    private static long parentPkOf(CreateTaskRequest req) {
        return parentPkOf(req.parentPk());
    }

    /** A-02：新建任务。 */
    @PostMapping("/plans/{planId}/tasks")
    public ResponseEntity<ApiResponse<Object>> create(
        @PathVariable Long planId,
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @Valid @RequestBody CreateTaskRequest req) {
        CreateTaskCommand cmd = req.toCommand(planId);
        TaskCommandService.TaskCreated created = commandService.create(cmd, parseUser(userId));
        // 新建也要广播：否则别人开着同一计划看不到新行，只能手动刷新
        eventBus.publish(planId, PlanEvent.TASK_STRUCTURE_CHANGED, PlanEvent.payload(
            "parentPk", parentPkOf(req),
            "affectedTaskCount", 1,
            "taskPk", created.taskPk(),
            "operatorId", userId == null ? "" : userId));
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.ok(created, TraceIdFilter.current()));
    }

    /** A-03：部分更新任务字段。 */
    @PatchMapping("/tasks/{taskPk}")
    public ApiResponse<Object> update(@PathVariable Long taskPk,
                                      @RequestHeader(value = "X-User-Id", required = false) String userId,
                                      @Valid @RequestBody UpdateTaskRequest req) {
        TaskCommandService.TaskUpdated updated =
            commandService.update(taskPk, req.toCommand(), parseUser(userId));
        // 广播放在控制器而不是服务层：服务层是领域事务的边界，
        // 让它依赖「谁在线」这种展示层概念，会把应用层拖进传输协议里
        eventBus.publish(updated.planId(), PlanEvent.TASK_UPDATED, PlanEvent.payload(
            "taskPk", updated.taskPk(), "version", updated.version(),
            "operatorId", userId == null ? "" : userId));
        return ApiResponse.ok(updated, TraceIdFilter.current());
    }

    /**
     * 显式清空截止日期（需求 V2.0 · 4.24，切片 S-14e，补 L-89）。
     *
     * <p>PATCH 的 null 在 A-03 里是「本次不改」，清空不能靠传 null 猜；这里走专门入口，
     * 乐观锁 version 必填（与 A-03 同口径），事件同 A-03 推 TASK_UPDATED。
     */
    @DeleteMapping("/tasks/{taskPk}/deadline")
    public ApiResponse<Object> clearDeadline(@PathVariable Long taskPk,
                                             @RequestHeader(value = "X-User-Id", required = false) String userId,
                                             @RequestParam int version) {
        TaskCommandService.TaskUpdated updated =
            commandService.clearDeadline(taskPk, version, parseUser(userId));
        eventBus.publish(updated.planId(), PlanEvent.TASK_UPDATED, PlanEvent.payload(
            "taskPk", updated.taskPk(), "version", updated.version(),
            "operatorId", userId == null ? "" : userId));
        return ApiResponse.ok(updated, TraceIdFilter.current());
    }

    /**
     * PATCH 实际开始/完成（需求 V2.0 · 4.14.2，切片 S-15b）。
     *
     * <p>{@code action=START/FINISH} 是自动打点（时间取服务端时钟，不信任客户端时间）；
     * {@code action=CORRECT} 是人工修正，原因必填、进审计。乐观锁 version 必填。
     */
    @PatchMapping("/tasks/{taskPk}/actual")
    public ApiResponse<Object> patchActual(@PathVariable Long taskPk,
                                           @RequestHeader(value = "X-User-Id", required = false) String userId,
                                           @Valid @RequestBody ActualTimeRequest req) {
        TaskCommandService.TaskUpdated updated =
            commandService.applyActual(taskPk, req.toCommand(), parseUser(userId));
        eventBus.publish(updated.planId(), PlanEvent.TASK_UPDATED, PlanEvent.payload(
            "taskPk", updated.taskPk(), "version", updated.version(),
            "operatorId", userId == null ? "" : userId));
        return ApiResponse.ok(updated, TraceIdFilter.current());
    }

    /**
     * PATCH 停用/激活任务（需求 V2.0 · 4.23，切片 S-16c）。
     *
     * <p>乐观锁 version 必填（同 A-03）；激活成功时响应带 {@code rescheduleRequired=true}，
     * 事件负载也写一份，前端据此跑标准重算预览（重算不在这里做，见服务层注释）。
     */
    @PatchMapping("/tasks/{taskPk}/active")
    public ApiResponse<Object> patchActive(@PathVariable Long taskPk,
                                           @RequestHeader(value = "X-User-Id", required = false) String userId,
                                           @Valid @RequestBody ActiveTaskRequest req) {
        TaskCommandService.TaskActiveResult result = commandService.setActive(taskPk,
            req.version(), req.active(), parseUser(userId));
        eventBus.publish(result.planId(), PlanEvent.TASK_UPDATED, PlanEvent.payload(
            "taskPk", result.taskPk(), "version", result.version(),
            "active", result.active(), "rescheduleRequired", result.rescheduleRequired(),
            "operatorId", userId == null ? "" : userId));
        return ApiResponse.ok(result, TraceIdFilter.current());
    }

    /** A-04：删除任务及其子树。 */
    @DeleteMapping("/tasks/{taskPk}")
    public ApiResponse<Object> delete(@PathVariable Long taskPk,
                                      @RequestHeader(value = "X-User-Id", required = false) String userId) {
        // 先取 planId：删完就查不到了，而广播要知道推到哪个频道
        Long planId = queryService.planIdOf(taskPk);
        int affected = commandService.delete(taskPk);
        eventBus.publish(planId, PlanEvent.TASK_STRUCTURE_CHANGED, PlanEvent.payload(
            "affectedTaskCount", affected,
            "deletedTaskPk", taskPk,
            "operatorId", userId == null ? "" : userId));
        return ApiResponse.ok(java.util.Map.of("affectedTaskCount", affected),
            TraceIdFilter.current());
    }

    /** A-05：移动/升降级。 */
    @PostMapping("/tasks/{taskPk}/move")
    public ApiResponse<Object> move(@PathVariable Long taskPk,
                                    @RequestHeader(value = "X-User-Id", required = false) String userId,
                                    @Valid @RequestBody MoveTaskRequest req) {
        TaskStructureService.TaskMoved moved =
            structureService.move(taskPk, req.toCommand(), parseUser(userId));
        eventBus.publish(queryService.planIdOf(taskPk), PlanEvent.TASK_STRUCTURE_CHANGED,
            PlanEvent.payload("taskPk", taskPk, "wbsCode", moved.wbsCode(),
                "affectedTaskCount", moved.affectedTaskCount(),
                "operatorId", userId == null ? "" : userId));
        return ApiResponse.ok(moved, TraceIdFilter.current());
    }

    /** A-06：批量排序（请求体须给出该父节点下**全部**子任务的目标顺序）。 */
    @PostMapping("/plans/{planId}/tasks/reorder")
    public ApiResponse<Object> reorder(@PathVariable Long planId,
                                       @Valid @RequestBody ReorderTasksRequest req) {
        TaskStructureService.ReorderResult result =
            structureService.reorder(planId, req.parentPk(), req.orderedTaskPks());
        eventBus.publish(planId, PlanEvent.TASK_STRUCTURE_CHANGED, PlanEvent.payload(
            "parentPk", parentPkOf(req.parentPk()), "affectedTaskCount", result.affectedTaskCount()));
        return ApiResponse.ok(result, TraceIdFilter.current());
    }

    private static Long parseUser(String userId) {
        if (userId == null || userId.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(userId.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** A-02 请求体（DTO 注解只做"形状"校验，业务校验在领域层）。 */
    public record CreateTaskRequest(
        Long parentPk,
        @NotBlank(message = "任务名称不能为空")
        @Size(max = 200, message = "任务名称不能超过 200 字") String name,
        Long stageId,
        Long systemId,
        @Min(value = 0, message = "工期不能为负数") @Max(value = 5_256_000, message = "工期超出上限")
        Integer durationValue,
        DurationUnit durationUnit,
        Long ownerId,
        List<Long> executorIds,
        boolean milestone,
        String manualTaskId,
        Instant planStart,
        Instant planFinish,
        ConstraintType constraintType,
        Instant constraintDate
    ) {

        public CreateTaskRequest {
            executorIds = executorIds == null ? java.util.List.of() : java.util.List.copyOf(executorIds);
        }
        CreateTaskCommand toCommand(Long planId) {
            return new CreateTaskCommand(planId, parentPk, name, stageId, systemId,
                durationValue, durationUnit, ownerId, executorIds, milestone, manualTaskId,
                planStart, planFinish, constraintType, constraintDate);
        }
    }

    /** A-03 请求体。 */    public record UpdateTaskRequest(
        @NotNull(message = "缺少 version，无法做并发校验") Integer version,
        @Size(max = 200, message = "任务名称不能超过 200 字") String name,
        @Min(value = 0, message = "工期不能为负数") Integer durationValue,
        DurationUnit durationUnit,
        Long ownerId,
        Long stageId,
        Long systemId,
        Instant planStart,
        Instant planFinish,
        boolean confirmFinished,
        Boolean timeLocked,
        Instant deadline
    ) {
        UpdateTaskCommand toCommand() {
            return new UpdateTaskCommand(version, name, durationValue, durationUnit,
                ownerId, stageId, systemId, planStart, planFinish, confirmFinished, timeLocked,
                deadline);
        }
    }

    /** 实际时间请求体（S-15b）。 */
    public record ActualTimeRequest(
        @NotNull(message = "缺少 version，无法做并发校验") Integer version,
        @NotNull(message = "缺少 action（START/FINISH/CORRECT）") ActualTimeCommand.Kind action,
        Instant actualStart,
        Instant actualFinish,
        @Size(max = 500, message = "修正原因不能超过 500 字") String reason
    ) {
        ActualTimeCommand toCommand() {
            return new ActualTimeCommand(version, action, actualStart, actualFinish, reason);
        }
    }

    /** 停用/激活请求体（S-16c）。 */
    public record ActiveTaskRequest(
        @NotNull(message = "缺少 version，无法做并发校验") Integer version,
        @NotNull(message = "缺少 active（true 激活 / false 停用）") Boolean active
    ) {
    }

    /** A-05 请求体。 */
    public record MoveTaskRequest(
        Long newParentPk,
        @Min(value = 1, message = "目标位置从 1 开始") int newSortNo,
        @NotNull(message = "缺少 expectedVersion，无法做并发校验") Integer expectedVersion
    ) {
        MoveTaskCommand toCommand() {
            return new MoveTaskCommand(newParentPk, newSortNo, expectedVersion);
        }
    }

    /** A-06 请求体。 */
    public record ReorderTasksRequest(
        Long parentPk,
        @NotEmpty(message = "orderedTaskPks 不能为空")
        List<@NotNull Long> orderedTaskPks
    ) {
    public ReorderTasksRequest {
        orderedTaskPks = orderedTaskPks == null ? java.util.List.of() : java.util.List.copyOf(orderedTaskPks);
    }
    }
}
