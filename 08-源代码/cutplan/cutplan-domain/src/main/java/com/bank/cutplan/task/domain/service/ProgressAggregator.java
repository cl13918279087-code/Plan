package com.bank.cutplan.task.domain.service;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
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
 * 摘要任务进度聚合（需求 V2.0 §4.14.1）。
 *
 * <p>与 {@link DurationAggregator} 同口径：摘要任务的进度**不是存储事实，是读时派生**，
 * 自底向上（level 降序）一遍扫描，子节点把「有效工期 + 有效进度」交给父节点。
 *
 * <p>算法：父节点进度 = Σ(子节点有效工期 × 子节点有效进度) / Σ(子节点有效工期)。
 * **不是算术平均**：三条 1 小时 + 一条 10 小时、进度分别为 100/100/100/0 时，
 * 加权为 3/13 ≈ 23.08%，算术平均 75% 会虚高数倍。
 *
 * <p>零权重退化：当某节点的全部直接子节点有效工期均为 0（如纯里程碑子树）时，
 * 权重之和为 0，加权平均无定义；此时按等权（算术）平均计算并在贡献明细中
 * 每条权重记 0——这是唯一允许出现算术平均的情形，调用方可用总权重识别。
 *
 * <p>可解释性：{@link ProgressRollup#contributors()} 返回参与计算的**直接子任务**
 * 及各自权重（有效工期分钟）与有效进度，可逐层向下追问直到叶子。
 *
 * <p>非活动任务（需求 4.23）不参与汇总：不贡献权重和进度、也不产出派生进度；
 * 父节点如果所有子节点都非活动，汇总进度记 0、贡献明细为空（不回退到存量的 progress）。
 */
public class ProgressAggregator {

    private final TaskRepository taskRepo;

    public ProgressAggregator(TaskRepository taskRepo) {
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
    }

    /** 一条直接子任务的贡献：权重为其有效工期（分钟），progress 为其有效进度。 */
    public record Contribution(Long taskPk, String taskId, long weightMinutes,
                               double progress) {
    }

    /** 节点汇总结果：加权进度 + 贡献明细（直接子任务）。 */
    public record ProgressRollup(double percent, List<Contribution> contributors) {

        public ProgressRollup {
            contributors = List.copyOf(contributors);
        }

        /** 权重之和；为 0 表示走了零权重等权退化的分支。 */
        public long totalWeightMinutes() {
            long sum = 0;
            for (Contribution c : contributors) {
                sum += c.weightMinutes();
            }
            return sum;
        }
    }

    /** 汇总过程中在父子之间传递的中间值。 */
    private record Effective(long minutes, double progress) {
    }

    /**
     * 计算该计划内所有汇总节点的派生进度。
     *
     * @param planId 计划主键
     * @return 父节点主键 → 汇总进度与贡献明细；叶子任务不出现在结果里
     */
    public Map<Long, ProgressRollup> aggregate(Long planId) {
        Objects.requireNonNull(planId, "planId");

        List<Task> tasks = new ArrayList<>(taskRepo.findByPlan(planId));
        tasks.sort(Comparator
            .comparingInt((Task t) -> levelOf(t)).reversed()
            .thenComparing(t -> t.wbsCode().value()));

        Map<Long, List<Contribution>> contributions = new HashMap<>();
        Map<Long, ProgressRollup> result = new HashMap<>();
        Set<Long> parentPks = parentPks(tasks);

        for (Task t : tasks) {
            if (!t.active()) {
                continue;
            }
            List<Contribution> children = contributions.get(t.id());
            Effective own;
            if (children != null) {
                ProgressRollup rollup = rollup(children);
                result.put(t.id(), rollup);
                long minutes = 0;
                for (Contribution c : children) {
                    minutes += c.weightMinutes();
                }
                own = new Effective(minutes, rollup.percent());
            } else if (parentPks.contains(t.id())) {
                // 有子节点但全为非活动：无参与汇总的子节点，进度记 0
                result.put(t.id(), new ProgressRollup(0, List.of()));
                own = new Effective(0, 0);
            } else {
                own = new Effective(
                    t.duration() == null ? 0 : t.duration().minutes(),
                    t.progress());
            }
            Long parentPk = t.parentId();
            if (parentPk != null) {
                contributions.computeIfAbsent(parentPk, k -> new ArrayList<>())
                    .add(new Contribution(t.id(), t.taskId().value(), own.minutes(),
                        own.progress()));
            }
        }
        return result;
    }

    /** 某节点的汇总进度；叶子返回自身进度。 */
    public double effectiveProgress(Long planId, Long taskPk) {
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(taskPk, "taskPk");
        Task task = taskRepo.findById(taskPk)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30207, String.valueOf(taskPk)));
        if (!task.active()) {
            return 0.0;
        }
        ProgressRollup rollup = aggregate(planId).get(taskPk);
        if (rollup != null) {
            return rollup.percent();
        }
        return task.progress();
    }

    private static Set<Long> parentPks(List<Task> tasks) {
        Set<Long> parents = new HashSet<>();
        for (Task t : tasks) {
            if (t.parentId() != null) {
                parents.add(t.parentId());
            }
        }
        return parents;
    }

    private static ProgressRollup rollup(List<Contribution> children) {
        long totalWeight = 0;
        double weighted = 0;
        for (Contribution c : children) {
            totalWeight += c.weightMinutes();
            weighted += c.weightMinutes() * c.progress();
        }
        double percent;
        if (totalWeight > 0) {
            percent = weighted / totalWeight;
        } else {
            double sum = 0;
            for (Contribution c : children) {
                sum += c.progress();
            }
            percent = sum / children.size();
        }
        return new ProgressRollup(percent, children);
    }

    private static int levelOf(Task task) {
        return task.wbsCode() == null ? 0 : task.wbsCode().level();
    }
}
