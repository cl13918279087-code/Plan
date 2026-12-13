package com.bank.cutplan.schedule.domain.repository;

import com.bank.cutplan.schedule.domain.model.ChangeSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 变更集仓储的内存实现（测试替身）。
 *
 * <p>与真实实现保持两处一致：保存后回填主键与创建时间；{@code markUndone}
 * 只能成功一次。撤销栈的语义（「跳过已撤销与撤销自身」）也在这里实现，
 * 否则应用层单测就测不出「连续撤销会把撤销再撤销一次」这类问题。
 */
public class InMemoryChangeSetRepository implements ChangeSetRepository {

    private final Map<Long, ChangeSet> store = new LinkedHashMap<>();
    private long seq = 0;

    @Override
    public void save(ChangeSet changeSet) {
        long id = changeSet.id() == null ? ++seq : changeSet.id();
        changeSet.restoreIdentity(id, Instant.now());
        store.put(id, changeSet);
    }

    @Override
    public Optional<ChangeSet> findById(Long changeSetId) {
        return Optional.ofNullable(store.get(changeSetId));
    }

    @Override
    public List<ChangeSet> findRecent(Long planId, int limit) {
        List<ChangeSet> result = new ArrayList<>();
        for (ChangeSet set : store.values()) {
            if (planId.equals(set.planId())) {
                result.add(set);
            }
        }
        result.sort((a, b) -> b.createdAt().compareTo(a.createdAt()));
        return result.subList(0, Math.min(limit, result.size()));
    }

    @Override
    public Optional<ChangeSet> findUndoableTop(Long planId) {
        ChangeSet top = null;
        for (ChangeSet set : store.values()) {
            if (!planId.equals(set.planId()) || set.isUndone() || set.isUndo()) {
                continue;
            }
            if (top == null || set.createdAt().isAfter(top.createdAt())) {
                top = set;
            }
        }
        return Optional.ofNullable(top);
    }

    @Override
    public int countAfter(Long planId, Long changeSetId) {
        int count = 0;
        for (ChangeSet set : store.values()) {
            if (planId.equals(set.planId()) && set.id() > changeSetId) {
                count++;
            }
        }
        return count;
    }

    @Override
    public void markUndone(Long changeSetId, Long undoChangeSetId) {
        ChangeSet set = store.get(changeSetId);
        if (set == null) {
            throw new IllegalArgumentException("变更集不存在：" + changeSetId);
        }
        if (set.isUndone()) {
            throw new IllegalStateException("该变更已撤销");
        }
        set.markUndoneBy(undoChangeSetId);
    }
}
