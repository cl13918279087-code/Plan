package com.bank.cutplan.application.task;

import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 任务树与列表查询（A-01 懒加载；甘特取数前置）。
 *
 * <p>一次只取一层的子节点，并顺带算出 {@code hasChildren}：
 * 前端据此决定是否渲染展开箭头，避免"点了才发现没孩子"的白闪。
 *
 * <p>为什么不做整棵树：5000 任务的整树一次返回会把首屏拖到秒级，
 * 而且用户绝大多数时候只看两三层。
 *
 * <p>{@code hasChildren} 走**一次批量 IN 查询**而不是逐节点 count：
 * 一层 200 个节点就是 200 次往返，正好坐在首屏关键路径上。
 * 这是 T-S1-11 的 P95 ≤400ms 指标能否达成的关键。
 */
public class TaskQueryService {

    private final TaskRepository taskRepo;
    private final PlanRepository planRepo;

    public TaskQueryService(TaskRepository taskRepo, PlanRepository planRepo) {
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
        this.planRepo = Objects.requireNonNull(planRepo, "planRepo");
    }

    /**
     * A-01：取某父节点下的一层子任务；{@code parentPk} 为 null 时取顶级。
     */
    public List<TaskNode> children(Long planId, Long parentPk) {
        requirePlan(planId);
        List<Task> tasks = taskRepo.findByParent(planId, parentPk);
        if (tasks.isEmpty()) {
            return List.of();
        }
        // 只需知道哪些父节点有子节点；按 plan 一次扫出（之前是把本层 id 全当 IN 参数）。
        Set<Long> withChildren = taskRepo.findParentIdsWithChildren(planId);
        List<TaskNode> nodes = new ArrayList<>(tasks.size());
        for (Task t : tasks) {
            nodes.add(toNode(t, withChildren.contains(t.id())));
        }
        return nodes;
    }

    /**
     * 任务所属计划；任务不存在时抛 E30222（与锁接口一致口径）。
     *
     * <p>只为「写完之后要广播到哪个计划频道」而存在：删除/移动的返回值里
     * 拿不到 planId，而广播又必须在控制器发生。
     */
    public Long planIdOf(Long taskPk) {
        return taskRepo.findById(taskPk)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30222))
            .planId();
    }

    /**
     * 列表查询：整棵树的扁平视图，按 WBS 顺序。
     *
     * <p>甘特与导出都从这里取数：它们需要的是「一排完整的行」，
     * 而不是点一次要一次的树。5000 行的量级下，一次返回比逐层拉取更快，
     * 也避免了展开状态与数据不同步。
     */
    public TaskList list(Long planId) {
        requirePlan(planId);
        List<Task> tasks = taskRepo.findByPlan(planId);
        // 10 万行的计划把 id 列表当 IN 参数会超 PG 的 65535 绑定参数上限（T-S5-06 实跑 500）；
        // 这层过滤本就多余，planId 已限定范围。
        Set<Long> withChildren = taskRepo.findParentIdsWithChildren(planId);
        List<TaskNode> rows = new ArrayList<>(tasks.size());
        for (Task t : tasks) {
            rows.add(toNode(t, withChildren.contains(t.id())));
        }
        return new TaskList(rows.size(), rows);
    }

    // ------------------------------------------------------------------

    private void requirePlan(Long planId) {
        if (planId == null) {
            throw new BusinessException(ErrorCode.E20002);
        }
        planRepo.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
    }

    /** 领域对象转节点视图；包内可见供 {@link TaskPageQueryService} 复用（同一份字段口径）。 */
    TaskNode toNode(Task t, boolean hasChildren) {
        return new TaskNode(
            t.id(), t.taskId().value(), t.parentId(),
            t.wbsCode() == null ? null : t.wbsCode().value(), t.sortNo(),
            t.name(), t.stageId(), t.systemId(),
            t.planTime() == null ? null : t.planTime().start(),
            t.planTime() == null ? null : t.planTime().finish(),
            t.duration() == null ? 0 : t.duration().minutes(),
            t.durationUnit() == null ? "MINUTE" : t.durationUnit().name(),
            t.isMilestone(), t.isTimeLocked(), t.status().name(), t.progress(),
            t.ownerId(), t.executorIds(), t.version(), hasChildren, t.deadline(), t.active(),
            t.actualStart(), t.actualFinish());
    }

    /**
     * 树节点视图。
     *
     * <p>刻意不返回聚合根对象：领域对象带事件缓冲与行为方法，
     * 直接序列化会把内部状态（含事件列表）泄漏给前端。
     *
     * <p>{@code actualStart}/{@code actualFinish} 为 4.14.2 实际打点（末位追加，L-90）：
     * 前端要据此显示「已打点」并在修正弹窗预填现值；未打点恒为 null。
     */
    public record TaskNode(
        Long taskPk, String taskId, Long parentPk, String wbsCode, int sortNo,
        String name, Long stageId, Long systemId,
        Instant planStart, Instant planFinish,
        int durationMinutes, String durationUnit,
        boolean milestone, boolean timeLocked, String status, int progress,
        Long ownerId, List<Long> executorIds, int version, boolean hasChildren,
        Instant deadline, boolean active,
        Instant actualStart, Instant actualFinish
    ) {

        public TaskNode {
            executorIds = executorIds == null ? List.of() : List.copyOf(executorIds);
        }
    }

    /** 扁平列表视图。 */
    public record TaskList(int total, List<TaskNode> items) {

        public TaskList {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }
}
