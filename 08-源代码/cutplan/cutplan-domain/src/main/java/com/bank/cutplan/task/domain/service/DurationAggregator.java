package com.bank.cutplan.task.domain.service;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 汇总工期聚合（对应设计 §5.3）。
 *
 * <p>汇总任务的工期**不是存储事实，是读时派生**：落库就要在每次子任务改动时级联更新
 * 所有祖先，并发下必然不一致。所以这里只算、只说结论，落不落缓存由调用方决定。
 *
 * <p>算法：按层级自底向上（level 降序）累加，子节点把「有效工期」交给父节点，
 * 有效工期 = 有子节点时的累加值，否则是自身存下来的工期。
 * 这样三层以上结构不必递归，一遍扫描即可。
 *
 * <p>非活动任务（需求 4.23）不参与汇总：它自己不产出派生工期、也不把工期交给父节点；
 * 父节点如果所有子节点都非活动，按零工期（不回退到存量的陈旧 duration）。
 */
public class DurationAggregator {

    private final TaskRepository taskRepo;

    public DurationAggregator(TaskRepository taskRepo) {
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
    }

    /**
     * 计算该计划内所有汇总节点的派生工期。
     *
     * @param planId 计划主键
     * @return 父节点主键 → 汇总工期；叶子任务不出现在结果里
     */
    public Map<Long, Duration> aggregate(Long planId) {
        Objects.requireNonNull(planId, "planId");

        List<Task> tasks = new ArrayList<>(taskRepo.findByPlan(planId));
        // 自底向上：父层的值必须等子层算完。同层之间互不影响，顺序随意，
        // 但同层内按 wbs 排一下，保证输出稳定、便于对表复核。
        tasks.sort(Comparator
            .comparingInt((Task t) -> levelOf(t)).reversed()
            .thenComparing(t -> t.wbsCode().value()));

        Map<Long, Duration> sumOfChildren = new HashMap<>();
        Map<Long, Duration> result = new HashMap<>();
        Set<Long> parentPks = parentPks(tasks);

        for (Task t : tasks) {
            if (!t.active()) {
                continue;
            }
            Duration own = sumOfChildren.get(t.id());
            if (own != null) {
                // 有子节点：自身工期以累加值为准，存量的 duration 视为陈旧缓存
                result.put(t.id(), own);
            } else if (parentPks.contains(t.id())) {
                // 有子节点但全为非活动：没有参与汇总的子节点，按零工期
                own = Duration.zero();
                result.put(t.id(), own);
            } else {
                own = t.duration() == null ? Duration.zero() : t.duration();
            }
            Long parentPk = t.parentId();
            if (parentPk != null) {
                sumOfChildren.merge(parentPk, own, Duration::plus);
            }
        }
        return result;
    }

    /** 某节点的汇总工期；叶子返回自身工期。 */
    public Duration effectiveDuration(Long planId, Long taskPk) {
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(taskPk, "taskPk");
        Task task = taskRepo.findById(taskPk)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30207, String.valueOf(taskPk)));
        if (!task.active()) {
            return Duration.zero();
        }
        Duration aggregated = aggregate(planId).get(taskPk);
        if (aggregated != null) {
            return aggregated;
        }
        return task.duration() == null ? Duration.zero() : task.duration();
    }

    /** 有子节点（父主键）的任务主键集合；不区分活动与否，用于识别「子节点全部非活动」。 */
    private static Set<Long> parentPks(List<Task> tasks) {
        Set<Long> parents = new HashSet<>();
        for (Task t : tasks) {
            if (t.parentId() != null) {
                parents.add(t.parentId());
            }
        }
        return parents;
    }

    private static int levelOf(Task task) {
        return task.wbsCode() == null ? 0 : task.wbsCode().level();
    }
}
