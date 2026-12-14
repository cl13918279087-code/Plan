package com.bank.cutplan.infrastructure.patrol.persistence;

import com.bank.cutplan.patrol.domain.model.PlanTaskStructure;
import com.bank.cutplan.patrol.domain.repository.PatrolRepository;
import java.util.ArrayList;
import java.util.List;

/** {@link PatrolRepository} 的 MyBatis 实现（T-S4-08）。 */
public class MyBatisPatrolRepository implements PatrolRepository {

    private final PatrolMapper mapper;

    public MyBatisPatrolRepository(PatrolMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<PlanTaskStructure> loadAllStructures() {
        List<PatrolMapper.StructureRow> rows = mapper.findAllStructures();
        List<PlanTaskStructure> out = new ArrayList<>(rows.size());
        for (PatrolMapper.StructureRow row : rows) {
            // sort_no / level 在库里是 NOT NULL，理论上不会为空；
            // 真为空说明表结构被人改过，用 0 顶上去让巡检报「层级/排序号异常」，
            // 不要在这里抛异常——巡检要的是把问题报出来，而不是自己也挂掉
            out.add(new PlanTaskStructure(row.planId, row.id, row.taskId, row.parentId,
                row.wbsCode, row.sortNo == null ? 0 : row.sortNo,
                row.level == null ? 0 : row.level));
        }
        return out;
    }

    @Override
    public List<String> findDuplicatedTaskIds() {
        return mapper.findDuplicatedTaskIds();
    }
}