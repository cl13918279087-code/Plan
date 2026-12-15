package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.plan.domain.repository.PlanListRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 计划列表读模型实现（D-13）。只读，无写路径。 */
public class MyBatisPlanListRepository implements PlanListRepository {

    private final PlanListMapper mapper;

    public MyBatisPlanListRepository(PlanListMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public List<PlanSummary> findByMember(long userId, int offset, int limit) {
        if (userId <= 0 || offset < 0 || limit <= 0) {
            // 参数不合法时返回空页，不抛异常：这是只读列表，没有「非法请求」可言，
            // 抛出去只会让前端把一次空结果当成系统故障
            return List.of();
        }
        List<PlanListMapper.Row> rows = mapper.findByMember(userId, offset, limit);
        List<PlanSummary> result = new ArrayList<>(rows == null ? 0 : rows.size());
        if (rows != null) {
            for (PlanListMapper.Row row : rows) {
                result.add(row.toSummary());
            }
        }
        return result;
    }

    @Override
    public long countByMember(long userId) {
        return userId <= 0 ? 0L : mapper.countByMember(userId);
    }
}
