package com.bank.cutplan.infrastructure.schedule.persistence;

import com.bank.cutplan.schedule.domain.model.ChangeField;
import com.bank.cutplan.schedule.domain.model.ChangeItem;
import com.bank.cutplan.schedule.domain.model.ChangeSet;
import com.bank.cutplan.schedule.domain.repository.ChangeSetRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.ChangeCause;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.apache.ibatis.exceptions.PersistenceException;

/**
 * 变更集仓储的 MyBatis 实现（T-S2-08）。
 *
 * <p>只提供「整体读」「整体写」：变更集与明细是一体记录，
 * 单独查明细或单独改明细都会让审计链断掉，因此不暴露这类方法。
 */
public class MyBatisChangeSetRepository implements ChangeSetRepository {

    /** PostgreSQL 唯一键违反。 */
    private static final String UNIQUE_VIOLATION = "23505";

    private final ChangeSetMapper mapper;

    public MyBatisChangeSetRepository(ChangeSetMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public void save(ChangeSet changeSet) {
        Objects.requireNonNull(changeSet, "changeSet");
        ChangeSetMapper.ChangeSetRow row = toRow(changeSet);
        mapper.insertSet(row);
        if (changeSet.itemCount() > 0) {
            mapper.insertItems(toItemRows(row.id, changeSet));
        }
        changeSet.restoreIdentity(row.id, row.createdAt);
    }

    @Override
    public Optional<ChangeSet> findById(Long changeSetId) {
        ChangeSetMapper.ChangeSetRow row = mapper.findSetById(changeSetId);
        return row == null ? Optional.empty()
            : Optional.of(toDomain(row, mapper.findItems(row.id)));
    }

    @Override
    public List<ChangeSet> findRecent(Long planId, int limit) {
        List<ChangeSet> result = new ArrayList<>();
        // 列表页不展开明细（可能上千项），需要明细时再按 id 取
        for (ChangeSetMapper.ChangeSetRow row : mapper.findRecent(planId, limit)) {
            result.add(toDomain(row, List.of()));
        }
        return result;
    }

    @Override
    public List<ChangeSet> findRecentOriginals(Long planId, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        List<ChangeSetMapper.ChangeSetRow> rows = mapper.findRecentOriginals(planId, limit);
        List<ChangeSet> result = new ArrayList<>(rows.size());
        // mapper 按时间倒序返回，这里反转为升序（撤销栈的深度判定要「早的在前」）
        for (int i = rows.size() - 1; i >= 0; i--) {
            result.add(toDomain(rows.get(i), List.of()));
        }
        return result;
    }

    @Override
    public Optional<ChangeSet> findUndoableTop(Long planId) {
        ChangeSetMapper.ChangeSetRow row = mapper.findUndoableTop(planId);
        return row == null ? Optional.empty()
            : Optional.of(toDomain(row, mapper.findItems(row.id)));
    }

    @Override
    public int countAfter(Long planId, Long changeSetId) {
        return mapper.countAfter(planId, changeSetId);
    }

    @Override
    public void markUndone(Long changeSetId, Long undoChangeSetId) {
        try {
            int updated = mapper.markUndone(changeSetId, undoChangeSetId);
            if (updated == 0) {
                // 0 行只有两种可能：变更集不存在，或它已被另一个撤销变更集标过
                if (mapper.findSetById(changeSetId) == null) {
                    throw new BusinessException(ErrorCode.E10001, "变更集不存在：" + changeSetId);
                }
                throw new BusinessException(ErrorCode.E30401, "该变更已撤销");
            }
        } catch (PersistenceException e) {
            if (e.getCause() instanceof java.sql.SQLException sql
                && UNIQUE_VIOLATION.equals(sql.getSQLState())) {
                // uk_change_undone：一个变更只能被撤销一次
                throw new BusinessException(ErrorCode.E30401, "该变更已撤销");
            }
            throw e;
        }
    }

    private static ChangeSetMapper.ChangeSetRow toRow(ChangeSet changeSet) {
        ChangeSetMapper.ChangeSetRow row = new ChangeSetMapper.ChangeSetRow();
        row.planId = changeSet.planId();
        row.cause = changeSet.cause().name();
        row.summary = changeSet.summary();
        row.itemCount = changeSet.itemCount();
        row.reversedFrom = changeSet.reversedFrom();
        row.operatorId = changeSet.operatorId();
        return row;
    }

    private static List<ChangeSetMapper.ChangeItemRow> toItemRows(Long changeSetId, ChangeSet set) {
        List<ChangeSetMapper.ChangeItemRow> rows = new ArrayList<>(set.itemCount());
        for (ChangeItem item : set.items()) {
            ChangeSetMapper.ChangeItemRow row = new ChangeSetMapper.ChangeItemRow();
            row.changeSetId = changeSetId;
            row.taskPk = item.taskPk();
            row.field = item.field().column();
            row.beforeValue = item.beforeValue();
            row.afterValue = item.afterValue();
            row.afterVersion = item.afterVersion();
            rows.add(row);
        }
        return rows;
    }

    private static ChangeSet toDomain(ChangeSetMapper.ChangeSetRow row,
                                      List<ChangeSetMapper.ChangeItemRow> items) {
        List<ChangeItem> domainItems = new ArrayList<>(items.size());
        for (ChangeSetMapper.ChangeItemRow it : items) {
            domainItems.add(new ChangeItem(null, it.changeSetId, it.taskPk,
                ChangeField.ofColumn(it.field), it.beforeValue, it.afterValue,
                it.afterVersion == null ? 0 : it.afterVersion));
        }
        return ChangeSet.rebuild(row.planId, ChangeCause.valueOf(row.cause), row.summary,
            domainItems,
            ChangeSet.Meta.of(row.id, row.reversedFrom, row.undoneBy,
                row.operatorId == null ? 0L : row.operatorId, row.createdAt));
    }
}
