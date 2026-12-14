package com.bank.cutplan.task.domain.repository;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Dependency;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 内存版依赖仓储（测试替身）。
 *
 * <p>必须与 {@code MyBatisDependencyRepository} 行为一致的地方：
 * 重复依赖抛 E30303、查询按计划隔离。只有这两条与生产实现对齐，
 * 应用层用例才有意义——替身太好说话，测出来的「通过」是假的。
 */
public class InMemoryDependencyRepository implements DependencyRepository {

    private final Map<Long, Dependency> store = new LinkedHashMap<>();
    private long seq = 0;

    @Override
    public List<Dependency> findByPlan(Long planId) {
        List<Dependency> out = new ArrayList<>();
        for (Dependency d : store.values()) {
            if (Objects.equals(d.planId(), planId)) {
                out.add(d);
            }
        }
        return out;
    }

    @Override
    public List<Dependency> findBySuccessor(Long planId, Long taskPk) {
        List<Dependency> out = new ArrayList<>();
        for (Dependency d : store.values()) {
            if (Objects.equals(d.planId(), planId) && d.pointsTo(taskPk)) {
                out.add(d);
            }
        }
        return out;
    }

    @Override
    public List<Dependency> findByPredecessor(Long planId, Long taskPk) {
        List<Dependency> out = new ArrayList<>();
        for (Dependency d : store.values()) {
            if (Objects.equals(d.planId(), planId) && d.comesFrom(taskPk)) {
                out.add(d);
            }
        }
        return out;
    }

    @Override
    public void save(Dependency dep) {
        if (exists(dep.planId(), dep.predecessorId(), dep.successorId())) {
            throw new BusinessException(ErrorCode.E30303);
        }
        long id = ++seq;
        store.put(id, Dependency.restore(id, dep.planId(), dep.predecessorId(),
            dep.successorId(), dep.depType(), dep.lagMinutes()));
    }

    @Override
    public boolean exists(Long planId, Long predecessorId, Long successorId) {
        for (Dependency d : store.values()) {
            if (Objects.equals(d.planId(), planId)
                && Objects.equals(d.predecessorId(), predecessorId)
                && Objects.equals(d.successorId(), successorId)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public int delete(Long planId, Long predecessorId, Long successorId) {
        List<Long> victims = new ArrayList<>();
        for (Map.Entry<Long, Dependency> e : store.entrySet()) {
            Dependency d = e.getValue();
            if (Objects.equals(d.planId(), planId)
                && Objects.equals(d.predecessorId(), predecessorId)
                && Objects.equals(d.successorId(), successorId)) {
                victims.add(e.getKey());
            }
        }
        for (Long id : victims) {
            store.remove(id);
        }
        return victims.size();
    }

    @Override
    public int deleteByTaskIds(Long planId, Collection<Long> taskPks) {
        int removed = 0;
        List<Long> victims = new ArrayList<>();
        for (Map.Entry<Long, Dependency> e : store.entrySet()) {
            Dependency d = e.getValue();
            if (Objects.equals(d.planId(), planId)
                && (taskPks.contains(d.predecessorId()) || taskPks.contains(d.successorId()))) {
                victims.add(e.getKey());
            }
        }
        for (Long id : victims) {
            store.remove(id);
            removed++;
        }
        return removed;
    }

    /** 测试辅助：直接铺数据，不经过唯一性校验。 */
    public void seed(long id, Long planId, Long pred, Long succ, int lagMinutes) {
        store.put(id, Dependency.restore(id, planId, pred, succ,
            com.bank.cutplan.task.domain.model.DepType.FS, lagMinutes));
        seq = Math.max(seq, id);
    }

    public int size() {
        return store.size();
    }
}
