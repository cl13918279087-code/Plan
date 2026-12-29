package com.bank.cutplan.application.task;

import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.query.TaskGroup;
import com.bank.cutplan.task.domain.query.TaskQueryCriteria;
import com.bank.cutplan.task.domain.query.TaskQueryPort;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 任务列表的筛选/排序/分页查询（需求 V2.0 · 4.17.1~4.17.3，切片 S-06b）。
 *
 * <p>为什么不并进 {@code TaskQueryService}：那个类被甘特、导出、懒加载树共用，
 * 改构造参数要同步 bootstrap 装配与大量用例；分页只是列表页这一条路径的需要。
 *
 * <p>不复用 {@code TaskQueryService.list} 做不分页回落：一旦回落，
 * 「只传筛选不传 size」的请求会把筛选整段丢掉，页面照样出数据、只是条数不对。
 * 唯一入口 {@link TaskQueryPort#findPage} 保证筛选与排序在任何情况下都生效。
 */
public class TaskPageQueryService {

    private final TaskQueryPort queryPort;
    private final TaskRepository taskRepo;
    private final PlanRepository planRepo;
    private final TaskQueryService queryService;

    public TaskPageQueryService(TaskQueryPort queryPort, TaskRepository taskRepo,
                                PlanRepository planRepo, TaskQueryService queryService) {
        this.queryPort = Objects.requireNonNull(queryPort, "queryPort");
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
        this.planRepo = Objects.requireNonNull(planRepo, "planRepo");
        this.queryService = Objects.requireNonNull(queryService, "queryService");
    }

    /**
     * 列表页取数：当前页 + 满足同一筛选条件的总数（拆两次取，总不是本页条数）。
     *
     * @param planId   计划主键；不存在抛 E20002
     * @param criteria 筛选/排序/分页；null 视为「不限、不分页」
     * @return 当前页与总数；不分页时 {@code page/size} 为 null（旧客户端只读 total/items）
     */
    public TaskPage page(Long planId, TaskQueryCriteria criteria) {
        if (planId == null) {
            throw new BusinessException(ErrorCode.E20002);
        }
        planRepo.findById(planId).orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        TaskQueryCriteria q = criteria == null ? TaskQueryCriteria.unpaged() : criteria;
        List<Task> rows = queryPort.findPage(planId, q);
        int total = queryPort.countPage(planId, q);
        List<TaskQueryService.TaskNode> items = new ArrayList<>(rows.size());
        if (rows.isEmpty()) {
            return new TaskPage(total, pageOf(q), sizeOf(q), items);
        }
        // 一次批量 IN 查询；不分页时与旧 list 同口径（同一份 hasChildren 集合）
        Set<Long> withChildren = taskRepo.findParentIdsWithChildren(planId);
        for (Task t : rows) {
            items.add(queryService.toNode(t, withChildren.contains(t.id())));
        }
        return new TaskPage(total, pageOf(q), sizeOf(q), items);
    }

    /**
     * 分组小计（S-06d，需求 4.17.3）：基数与 {@link #page} 的 {@code total} 一致——
     * 筛选后的全部任务（不受分页影响）。页面把「总数」与小计放一起看，
     * 若这里改成按当前页算，两边数字就不一致。
     *
     * @param planId   计划主键；不存在抛 E20002
     * @param criteria 筛选条件（null 视为不限）；排序与分页被忽略
     * @param groupBy  分组维度；null 抛 E10001（入口必须先校验，不能默认为不分组）
     * @return 分组小计；无任务时为空表
     */
    public List<TaskGroup> groups(Long planId, TaskQueryCriteria criteria, TaskGroup.GroupBy groupBy) {
        if (planId == null) {
            throw new BusinessException(ErrorCode.E20002);
        }
        planRepo.findById(planId).orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        if (groupBy == null || groupBy.column() == null) {
            // CUSTOM_FIELD 没有固定列，走 groupsByCustomField；这里静默放行会把 null 拼进 SQL
            throw new BusinessException(ErrorCode.E10001);
        }
        TaskQueryCriteria q = criteria == null ? TaskQueryCriteria.unpaged() : criteria;
        return queryPort.groupBy(planId, q, groupBy);
    }

    /**
     * 按自定义字段列分组小计（S-40，需求 4.17.3 第 4 维度）。
     *
     * <p>口径与 {@link #groups} 完全一致（基数 = 筛选后的全部任务，分页不影响），
     * 只多一步：列键必须给且不超长。列键为空时不能默默退化成「不分组」——
     * 页面会显示没有分组头，用户只会以为功能没生效。
     *
     * @param planId   计划主键；不存在抛 E20002
     * @param criteria 筛选条件（null 视为不限）；排序与分页被忽略
     * @param fieldKey 自定义字段列键（非空、≤ 50 字符，否则 E10001）
     * @return 分组小计；未填该列的任务归入 {@code key=null} 桶
     */
    public List<TaskGroup> groupsByCustomField(Long planId, TaskQueryCriteria criteria, String fieldKey) {
        if (planId == null) {
            throw new BusinessException(ErrorCode.E20002);
        }
        planRepo.findById(planId).orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        String key = fieldKey == null ? null : fieldKey.trim();
        if (key == null || key.isEmpty() || key.length() > TaskQueryCriteria.CustomFieldFilter.MAX_KEY_LENGTH) {
            throw new BusinessException(ErrorCode.E10001);
        }
        TaskQueryCriteria q = criteria == null ? TaskQueryCriteria.unpaged() : criteria;
        return queryPort.groupByCustom(planId, q, key);
    }

    private static Integer pageOf(TaskQueryCriteria q) {
        return q.paged() ? q.page().page() : null;
    }

    private static Integer sizeOf(TaskQueryCriteria q) {
        return q.paged() ? q.page().size() : null;
    }

    /**
     * 列表页响应。{@code total} 与 {@code items} 的字段名与旧 {@code TaskList} 一致，
     * 只增 {@code page/size}（不分页时为 null），旧客户端不受影响。
     *
     * <p>{@code groups}（S-06d2）：请求带 {@code groupBy} 时为分组小计（按筛选后的全部任务算，
     * 不受分页影响）；未请求时为 null——与「请求了但一条任务都没有」（空表）区分开，
     * 前端据此决定要不要画分组头。旧的四参构造保留，语义等于「未请求分组」。
     */
    public record TaskPage(int total, Integer page, Integer size,
                           List<TaskQueryService.TaskNode> items, List<TaskGroup> groups) {

        public TaskPage {
            items = items == null ? List.of() : List.copyOf(items);
            groups = groups == null ? null : List.copyOf(groups);
        }

        /** 未请求分组时的响应（旧行为）。 */
        public TaskPage(int total, Integer page, Integer size,
                        List<TaskQueryService.TaskNode> items) {
            this(total, page, size, items, null);
        }
    }
}
