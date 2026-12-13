package com.bank.cutplan.task.domain.model;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.Objects;

/**
 * 依赖关系（聚合根，跨两个 Task）。
 *
 * <p>它不是 {@code Task} 的一部分：一条依赖同时属于前置任务和后继任务，
 * 塞进任何一个 {@code Task} 里都会让另一边看不见它，出现「A 改完 B 不知道」的经典问题。
 * 所以它独立成聚合，靠 {@code predecessor_id / successor_id} 两个引用来表达。
 *
 * <p>一期只有 FS（见 {@link DepType}），{@code lag_minutes} 允许为负——
 * 负 lag 表示「前置一完成就可以提前开工」，是割接计划里压缩窗口的常规手段。
 * 负 lag 让后继完成时间早于开工时间的病态情况不在这里拦，那是正推计算的职责
 * （设计 §5.4.5：按工期压缩处理并记 WARN），在这里拦会把合法输入误判为非法。
 */
public final class Dependency {

    /** 主键；新建时为 null，落库后由数据库回填。 */
    private final Long id;
    private final Long planId;
    private final Long predecessorId;
    private final Long successorId;
    private final String depType;
    private final int lagMinutes;

    private Dependency(Long id, Long planId, Long predecessorId, Long successorId,
                       String depType, int lagMinutes) {
        this.id = id;
        this.planId = planId;
        this.predecessorId = predecessorId;
        this.successorId = successorId;
        this.depType = depType;
        this.lagMinutes = lagMinutes;
    }

    /**
     * 新建一条依赖。
     *
     * <p>这里只做「单条依赖自身」能判断的事：两端不能是同一个任务、类型必须是一期支持的 FS。
     * 成环、跨计划这两类判断需要看到全图或两端任务，属于 {@code CycleDetector} 与调用方的职责——
     * 把它们写进构造函数只会得到一堆拿不到数据的空壳校验。
     *
     * @param lagMinutes 滞后分钟数，可为负（提前）
     */
    public static Dependency create(Long planId, Long predecessorId, Long successorId,
                                    String depType, int lagMinutes) {
        Objects.requireNonNull(planId, "planId");
        if (Objects.equals(predecessorId, successorId)) {
            // 自环在单条依赖上就能判定，不必等环检测
            throw new BusinessException(ErrorCode.E30301);
        }
        if (!DepType.FS.equals(depType)) {
            throw new BusinessException(ErrorCode.E10001, "依赖类型仅支持 FS，实际为 " + depType);
        }
        return new Dependency(null, planId, predecessorId, successorId, depType, lagMinutes);
    }

    /** 仓储还原通道；与 {@code Task.restore} 同理，只给持久化层用。 */
    public static Dependency restore(Long id, Long planId, Long predecessorId, Long successorId,
                                     String depType, int lagMinutes) {
        return new Dependency(id, planId, predecessorId, successorId, depType, lagMinutes);
    }

    public Long id() {
        return id;
    }

    public Long planId() {
        return planId;
    }

    public Long predecessorId() {
        return predecessorId;
    }

    public Long successorId() {
        return successorId;
    }

    public String depType() {
        return depType;
    }

    public int lagMinutes() {
        return lagMinutes;
    }

    /** 依赖是否指向给定任务为后继。 */
    public boolean pointsTo(Long taskPk) {
        return Objects.equals(successorId, taskPk);
    }

    /** 依赖是否从给定任务出发。 */
    public boolean comesFrom(Long taskPk) {
        return Objects.equals(predecessorId, taskPk);
    }

    /** 依赖两端是否都落在给定集合内（用于删除子树时判定内部边）。 */
    public boolean isInternalTo(java.util.Set<Long> taskPks) {
        return taskPks.contains(predecessorId) && taskPks.contains(successorId);
    }

    @Override
    public String toString() {
        return "Dependency{" + predecessorId + " -> " + successorId
            + ", " + depType + ", lag=" + lagMinutes + "min}";
    }
}
