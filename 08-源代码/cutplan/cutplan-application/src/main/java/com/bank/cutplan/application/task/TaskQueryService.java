package com.bank.cutplan.application.task;

import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 任务树查询（A-01 懒加载）。
 *
 * <p>一次只取一层的子节点，并顺带算出 {@code hasChildren}：
 * 前端据此决定是否渲染展开箭头，避免"点了才发现在没孩子"的白闪。
 *
 * <p>为什么不做整棵树：5000 任务的整树一次返回会把首屏拖到秒级，
 * 而且用户绝大多数时候只看两三层。
 */
public class TaskQueryService {

    private final TaskRepository taskRepo;
    private final PlanRepository planRepo;

    public TaskQueryService(TaskRepository taskRepo, PlanRepository planRepo) {
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
        this.planRepo = Objects.requireNonNull(planRepo, "planRepo");
    }

    /**
     * 取某父节点下的一层子任务；{@code parentPk} 为 null 时取顶级。
     */
    public List<TaskNode> children(Long planId, Long parentPk) {
        planRepo.findById(planId)
            .orElseThrow(() -> new com.bank.cutplan.shared.BusinessException(
                com.bank.cutplan.shared.ErrorCode.E20002));
        List<Task> tasks = taskRepo.findByParent(planId, parentPk);
        List<TaskNode> nodes = new ArrayList<>(tasks.size());
        for (Task t : tasks) {
            nodes.add(new TaskNode(
                t.id(), t.taskId().value(), t.parentId(),
                t.wbsCode() == null ? null : t.wbsCode().value(), t.sortNo(),
                t.name(), t.stageId(), t.systemId(),
                t.planTime() == null ? null : t.planTime().start(),
                t.planTime() == null ? null : t.planTime().finish(),
                t.duration() == null ? 0 : t.duration().minutes(), t.durationUnit() == null ? "MINUTE" : t.durationUnit().name(),
                t.isMilestone(), t.isTimeLocked(), t.status().name(), t.progress(),
                t.ownerId(), t.executorIds(), t.version(),
                t.isSummary() && taskRepo.countChildren(planId, t.id()) > 0
            ));
        }
        return nodes;
    }

    /**
     * 树节点视图。
     *
     * <p>刻意不返回聚合根对象：领域对象带事件缓冲与行为方法，
     * 直接序列化会把内部状态（含事件列表）泄漏给前端。
     */
    public record TaskNode(
        Long taskPk, String taskId, Long parentPk, String wbsCode, int sortNo,
        String name, Long stageId, Long systemId,
        Instant planStart, Instant planFinish,
        int durationMinutes, String durationUnit,
        boolean milestone, boolean timeLocked, String status, int progress,
        Long ownerId, List<Long> executorIds, int version, boolean hasChildren
    ) {
    }
}
