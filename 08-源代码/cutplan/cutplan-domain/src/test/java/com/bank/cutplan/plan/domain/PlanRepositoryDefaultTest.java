package com.bank.cutplan.plan.domain;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.repository.PlanRepository;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 计划仓储端口默认实现的行为（S-20b3a）。
 *
 * <p>{@code insert} 的默认实现故意抛 {@code UnsupportedOperationException}：
 * 只读替身不用实现写入口，但生产实现漏掉它时必须当场炸，
 * 不能悄悄返回 0 被上层当成「新计划主键是 0」继续往下挂任务。
 */
class PlanRepositoryDefaultTest {

    @Test
    @DisplayName("未实现写入口的仓储调 insert 必须炸，不能返回 0 假装配好了")
    void defaultInsertThrows() {
        PlanRepository readOnly = pk -> Optional.empty();
        Plan plan = Plan.create("P-DEF", "只读替身", "B-1",
            com.bank.cutplan.task.domain.model.TimeRange.of(
                java.time.Instant.parse("2027-01-10T00:00:00Z"),
                java.time.Instant.parse("2027-01-11T00:00:00Z")), 1L);

        assertThatThrownBy(() -> readOnly.insert(plan, 1001L))
            .isInstanceOf(UnsupportedOperationException.class)
            .hasMessageContaining("未支持计划创建");
    }
}
