package com.bank.cutplan.task.domain.repository;

import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 内存版任务仓储，仅用于领域单测。
 *
 * <p>刻意**不复刻**数据库行为（没有事务、没有乐观锁冲突）：
 * 单测要验证的是领域规则，把 DB 语义也模拟进来，测试就很难说清失败原因。
 * 真正的持久化语义由集成测试对真库验证。
 */
public class InMemoryTaskRepository implements TaskRepository {

    private final Map<Long, Task> store = new LinkedHashMap<>();
    private final Map<Long, DerivedUpdate> derived = new LinkedHashMap<>();
    private long seq = 0;

    /** 已落库的派生字段（taskPk → is_critical/total_float），供断言。 */
    public Map<Long, DerivedUpdate> derivedFlags() {
        return derived;
    }

    @Override
    public Optional<Task> findById(Long taskPk) {
        return Optional.ofNullable(store.get(taskPk));
    }

    @Override
    public Optional<Task> findByTaskId(String taskId) {
        return store.values().stream()
            .filter(t -> t.taskId().value().equals(taskId))
            .findFirst();
    }

    @Override
    public boolean existsByTaskId(String taskId) {
        return store.values().stream()
            .anyMatch(t -> t.taskId().value().equals(taskId) && !t.isDeleted());
    }

    @Override
    public List<Task> findByParent(Long planId, Long parentId) {
        List<Task> result = new ArrayList<>();
        for (Task t : store.values()) {
            if (!t.planId().equals(planId) || t.isDeleted()) {
                continue;
            }
            if (parentId == null ? t.parentId() == null : parentId.equals(t.parentId())) {
                result.add(t);
            }
        }
        result.sort(Comparator.comparingInt(Task::sortNo));
        return result;
    }

    @Override
    public List<Task> findByPlan(Long planId) {
        List<Task> result = new ArrayList<>();
        for (Task t : store.values()) {
            if (t.planId().equals(planId) && !t.isDeleted()) {
                result.add(t);
            }
        }
        result.sort(Comparator.comparing(t -> t.wbsCode().value()));
        return result;
    }

    @Override
    public List<Task> findSubtree(Long planId, String prefix) {
        List<Task> result = new ArrayList<>();
        for (Task t : store.values()) {
            if (!t.planId().equals(planId) || t.isDeleted()) {
                continue;
            }
            String code = t.wbsCode().value();
            if (code.startsWith(prefix)) {
                result.add(t);
            }
        }
        return result;
    }

    @Override
    public List<Task> findByIds(java.util.Collection<Long> taskPks) {
        List<Task> result = new ArrayList<>();
        if (taskPks == null) {
            return result;
        }
        for (Long pk : taskPks) {
            Task t = store.get(pk);
            if (t != null && !t.isDeleted()) {
                result.add(t);
            }
        }
        return result;
    }

    @Override
    public List<Task> findByPlanWindow(Long planId, java.time.Instant windowStart,
                                       java.time.Instant windowEnd, int limit, int offset) {
        List<Task> matching = windowTasks(planId, windowStart, windowEnd);
        int from = Math.min(Math.max(0, offset), matching.size());
        int to = Math.min(from + Math.max(0, limit), matching.size());
        return new ArrayList<>(matching.subList(from, to));
    }

    @Override
    public int countByPlanWindow(Long planId, java.time.Instant windowStart,
                                 java.time.Instant windowEnd) {
        return windowTasks(planId, windowStart, windowEnd).size();
    }

    /** 从已落库的派生字段读回（与 updateDerivedBatch 同源），能反映重算后的真实值。 */
    @Override
    public List<ScheduleDerived> findScheduleDerived(List<Long> taskPks) {
        if (taskPks == null || taskPks.isEmpty()) {
            return List.of();
        }
        List<ScheduleDerived> out = new ArrayList<>();
        for (Long pk : taskPks) {
            DerivedUpdate u = derived.get(pk);
            if (u != null) {
                out.add(new ScheduleDerived(pk, u.critical(), u.totalFloatMinutes()));
            }
        }
        return out;
    }

    /** 视窗内的任务：与视窗有交集的（跨边界的也要，用户最想看的就是它）。 */
    private List<Task> windowTasks(Long planId, java.time.Instant windowStart,
                                   java.time.Instant windowEnd) {
        List<Task> matching = new ArrayList<>();
        for (Task task : store.values()) {
            if (!planId.equals(task.planId()) || task.isDeleted() || task.planTime() == null) {
                continue;
            }
            boolean overlaps = !task.planTime().finish().isBefore(windowStart)
                && !task.planTime().start().isAfter(windowEnd);
            if (overlaps) {
                matching.add(task);
            }
        }
        matching.sort(java.util.Comparator
            .comparing((Task t) -> t.planTime().start())
            .thenComparing(t -> t.wbsCode().value()));
        return matching;
    }

    @Override
    public int updateScheduleBatch(List<ScheduleUpdate> updates, long operatorId) {
        int affected = 0;
        for (ScheduleUpdate update : updates) {
            Task task = store.get(update.taskPk());
            if (task == null || task.version() != update.expectedVersion()) {
                // 版本对不上：不写，调用方据此判定为漂移
                continue;
            }
            if (update.clearTime()) {
                // 与生产 SQL 的 clearScheduleBatch 对齐：只清时间，工期不动
                task.clearSchedule();
                task.restoreIdentity(task.id(), task.version() + 1);
                store.put(task.id(), task);
                affected++;
                continue;
            }
            TimeRange range = TimeRange.of(update.planStart(), update.planFinish());
            task.applySchedule(range, ChangeCause.CASCADE);
            if (update.durationMinutes() != null && !task.isSummary()) {
                task.changeDuration(Duration.ofMinutes(update.durationMinutes()),
                    DurationUnit.MINUTE);
            }
            task.restoreIdentity(task.id(), task.version() + 1);
            store.put(task.id(), task);
            affected++;
        }
        return affected;
    }

    @Override
    public int normalizeTimeSource(List<Long> taskPks, long operatorId) {
        if (taskPks == null || taskPks.isEmpty()) {
            return 0;
        }
        int affected = 0;
        for (Long pk : taskPks) {
            Task task = store.get(pk);
            if (task == null || task.isDeleted()) {
                continue;
            }
            // 与生产 SQL 对齐：来源退回 SCHEDULED、清留痕、约束清成 ASAP，不动 version
            task.changeConstraint(ConstraintType.ASAP, null);
            task.markScheduledTime();
            affected++;
        }
        return affected;
    }

    @Override
    public int updateDerivedBatch(List<DerivedUpdate> updates, long operatorId) {
        if (updates == null || updates.isEmpty()) {
            return 0;
        }
        int affected = 0;
        for (DerivedUpdate u : updates) {
            Task task = store.get(u.taskPk());
            if (task == null || task.isDeleted()) {
                // 与生产 SQL 的 notDeleted 条件对齐：软删行更新不到，计入行数差额
                continue;
            }
            derived.put(u.taskPk(), u);
            affected++;
        }
        return affected;
    }

    @Override
    public Long save(Task task) {
        if (task.id() == null) {
            long pk = ++seq;
            task.restoreIdentity(pk, task.version());
            store.put(pk, task);
            return pk;
        }
        store.put(task.id(), task);
        return task.id();
    }

    @Override
    public void saveAll(List<Task> tasks) {
        for (Task t : tasks) {
            save(t);
        }
    }

    @Override
    public void updateWbsBatch(List<WbsUpdate> updates) {
        for (WbsUpdate u : updates) {
            Task t = store.get(u.taskPk());
            if (t != null) {
                t.renumber(u.wbsCode(), u.sortNo());
            }
        }
    }

    @Override
    public int rewriteSubtreePrefix(Long planId, String oldPrefix, String newPrefix, Long excludePk) {
        int affected = 0;
        for (Task t : store.values()) {
            if (!t.planId().equals(planId) || t.isDeleted()) {
                continue;
            }
            if (excludePk != null && excludePk.equals(t.id())) {
                continue;
            }
            String code = t.wbsCode().value();
            // 与 SQL 同口径：前缀带点号，只匹配真正的子孙（"1." 不命中 "12"）
            if (code.startsWith(oldPrefix)) {
                String replaced = newPrefix + code.substring(oldPrefix.length());
                t.renumber(WbsCode.of(replaced), t.sortNo());
                affected++;
            }
        }
        return affected;
    }

    @Override
    public void markSummary(Long taskPk, boolean summary) {
        Task t = store.get(taskPk);
        if (t != null) {
            t.markSummary(summary);
        }
    }

    @Override
    public int markDeletedSubtree(Long planId, String wbsPrefix) {
        int affected = 0;
        for (Task t : store.values()) {
            if (!t.planId().equals(planId) || t.isDeleted() || t.wbsCode() == null) {
                continue;
            }
            String code = t.wbsCode().value();
            if (code.equals(wbsPrefix) || code.startsWith(wbsPrefix + ".")) {
                t.markDeleted();
                affected++;
            }
        }
        return affected;
    }

    @Override
    public int countChildren(Long planId, Long parentId) {
        return findByParent(planId, parentId).size();
    }

    @Override
    public java.util.Set<Long> findParentIdsWithChildren(Long planId) {
        java.util.Set<Long> result = new java.util.HashSet<>();
        for (Task t : store.values()) {
            if (!t.planId().equals(planId) || t.isDeleted() || t.parentId() == null) {
                continue;
            }
            result.add(t.parentId());
        }
        return result;
    }

    @Override
    public Optional<WbsCode> findWbsCode(Long taskPk) {
        return Optional.ofNullable(store.get(taskPk)).map(Task::wbsCode);
    }

    /** 测试辅助：清空。 */
    public void clear() {
        store.clear();
        seq = 0;
    }
}