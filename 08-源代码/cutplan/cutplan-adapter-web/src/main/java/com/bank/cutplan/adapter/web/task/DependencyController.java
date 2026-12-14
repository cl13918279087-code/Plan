package com.bank.cutplan.adapter.web.task;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.application.task.AddDependencyCommand;
import com.bank.cutplan.application.task.DependencyCommandService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 依赖接口（T-S3-07：甘特拖拽连线建依赖）。
 *
 * <p>路径里的 {@code taskPk} 是**后继**任务：前端从 A 的右边缘拉到 B，
 * 语义就是「A 完成 → B 开始」，A 是前置、B 是后继。把后继放路径、
 * 前置放请求体，是因为「给某个任务加入边」比「给某个任务加出边」更贴合表结构
 * （dependency.successor_id 是这条边的主体）。
 */
@RestController
@RequestMapping("/api/v1")
public class DependencyController {

    private final DependencyCommandService commandService;

    public DependencyController(DependencyCommandService commandService) {
        this.commandService = commandService;
    }

    /** 建依赖：body 只给前置与 lag，后继来自路径。 */
    @PostMapping("/tasks/{taskPk}/dependencies")
    public ResponseEntity<ApiResponse<Object>> create(
        @PathVariable("taskPk") Long taskPk,
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @Valid @RequestBody AddDependencyRequest req) {

        DependencyCommandService.DependencyAdded added = commandService.add(
            taskPk, new AddDependencyCommand(req.predecessorPk(), req.lagMinutes()),
            parseUser(userId));
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.ok(new CreateDependencyResponse(added.predecessorPk(),
                added.successorPk(), added.lagMinutes()), TraceIdFilter.current()));
    }

    /** 删依赖：路径是后继，前置用查询参数（与建依赖方向相反，因为删的是入边）。 */
    @DeleteMapping("/tasks/{taskPk}/dependencies")
    public ApiResponse<Object> remove(
        @PathVariable("taskPk") Long taskPk,
        @RequestParam("predecessorPk") Long predecessorPk,
        @RequestHeader(value = "X-User-Id", required = false) String userId) {

        int removed = commandService.remove(taskPk, predecessorPk, parseUser(userId));
        return ApiResponse.ok(java.util.Map.of("removedCount", removed),
            TraceIdFilter.current());
    }

    /** 操作人：未接入身份前退回系统用户，与任务接口保持一致。 */
    private static long parseUser(String userId) {
        if (userId == null || userId.isBlank()) {
            return 0L;
        }
        try {
            long parsed = Long.parseLong(userId.trim());
            return parsed > 0 ? parsed : 0L;
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** 建依赖请求体。 */
    public record AddDependencyRequest(
        @NotNull(message = "缺少 predecessorPk，无法确定前置任务") Long predecessorPk,
        @Min(value = -525_600, message = "滞后时间不能早于一年")
        @Max(value = 525_600, message = "滞后时间不能晚于一年") int lagMinutes
    ) {
    }

    /** 建依赖响应体。 */
    public record CreateDependencyResponse(Long predecessorPk, Long successorPk, int lagMinutes) {
    }
}