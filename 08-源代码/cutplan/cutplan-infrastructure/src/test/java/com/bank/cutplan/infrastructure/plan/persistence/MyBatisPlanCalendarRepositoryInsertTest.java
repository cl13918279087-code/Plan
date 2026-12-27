package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.bank.cutplan.plan.domain.PlanCalendar;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 日历创建端口的静默错分支（S-20b3b1，不触库）。
 *
 * <p>插入返回 0 行或主键没回填时，若仓储不报错，调用方会拿着 {@code null} 主键
 * 去写计划行的 {@code calendar_id}——新计划挂一本「不存在的日历」，
 * 排程读回时退化成 7×24，时间全错却没有任何报错。故此处必须当场炸。
 */
class MyBatisPlanCalendarRepositoryInsertTest {

    @Test
    @DisplayName("插入未生效（affected=0）当场炸，不返回 0 当成功")
    void zeroAffectedRowsFailsLoudly() {
        MyBatisPlanCalendarRepository repo = repoWith(0, false);
        PlanCalendar calendar = PlanCalendar.continuous(7L, "默认 7×24");

        Throwable thrown = catchThrowable(() -> repo.insert(calendar, 1001L));

        assertThat(thrown).isInstanceOf(IllegalStateException.class);
        assertThat(thrown).hasMessageContaining("affected=0");
        assertThat(calendar.id()).isNull();
    }

    @Test
    @DisplayName("插入返回 1 但主键未回填也炸：拿不到 id 就没法挂到计划上")
    void missingGeneratedKeyFailsLoudly() {
        MyBatisPlanCalendarRepository repo = repoWith(1, false);
        PlanCalendar calendar = PlanCalendar.continuous(7L, "默认 7×24");

        Throwable thrown = catchThrowable(() -> repo.insert(calendar, 1001L));

        assertThat(thrown).isInstanceOf(IllegalStateException.class);
        assertThat(thrown).hasMessageContaining("id=null");
    }

    /** @param rows 插入返回行数；@param backfill 是否回填生成主键 */
    private static MyBatisPlanCalendarRepository repoWith(int rows, boolean backfill) {
        PlanCalendarMapper mapper = new PlanCalendarMapper() {
            @Override
            public PlanCalendarMapper.CalendarRow findById(Long id) {
                return null;
            }

            @Override
            public List<PlanCalendarMapper.CalendarRow> findByPlan(Long planId) {
                return List.of();
            }

            @Override
            public int insert(PlanCalendarMapper.CalendarRow row, long operatorId) {
                if (backfill) {
                    row.id = 42L;
                }
                return rows;
            }
        };
        return new MyBatisPlanCalendarRepository(mapper);
    }

    @Test
    @DisplayName("成功路径回填身份并返回主键")
    void successRestoresIdentity() {
        MyBatisPlanCalendarRepository repo = repoWith(1, true);
        PlanCalendar calendar = PlanCalendar.continuous(7L, "默认 7×24");

        assertThat(repo.insert(calendar, 1001L)).isEqualTo(42L);
        assertThat(calendar.id()).isEqualTo(42L);
        assertThat(repo.findById(42L)).isEmpty();
    }
}
