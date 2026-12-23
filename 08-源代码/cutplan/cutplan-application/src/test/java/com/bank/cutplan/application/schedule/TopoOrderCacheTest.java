package com.bank.cutplan.application.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.schedule.domain.service.DependencyGraph;
import com.bank.cutplan.schedule.domain.service.TopoSort;
import com.bank.cutplan.schedule.domain.service.TopoSort.TopoOrder;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-S2-04 配套：拓扑序按计划版本缓存。
 */
class TopoOrderCacheTest {

    private static TopoOrder order(long... pks) {
        // 用一条正向链造图：pks[i] → pks[i+1]
        List<Long> tasks = new java.util.ArrayList<>();
        for (long pk : pks) {
            tasks.add(pk);
        }
        List<Dependency> deps = new java.util.ArrayList<>();
        for (int i = 0; i + 1 < pks.length; i++) {
            deps.add(Dependency.create(1L, pks[i], pks[i + 1], DepType.FS, 0));
        }
        return TopoSort.of(DependencyGraph.build(tasks, deps));
    }

    @Test
    @DisplayName("同版本命中缓存，loader 只执行一次")
    void hitsCacheForSameVersion() {
        TopoOrderCache cache = new TopoOrderCache();
        AtomicInteger loads = new AtomicInteger();

        TopoOrder first = cache.get(1L, 7L, () -> {
            loads.incrementAndGet();
            return order(1L, 2L);
        });
        TopoOrder second = cache.get(1L, 7L, () -> {
            loads.incrementAndGet();
            return order(1L, 2L);
        });

        assertThat(loads).hasValue(1);
        assertThat(second).isSameAs(first);
    }

    @Test
    @DisplayName("计划版本变化后重算，返回新序")
    void reloadsOnVersionChange() {
        TopoOrderCache cache = new TopoOrderCache();
        AtomicInteger loads = new AtomicInteger();

        cache.get(1L, 7L, () -> {
            loads.incrementAndGet();
            return order(1L, 2L);
        });
        TopoOrder afterChange = cache.get(1L, 8L, () -> {
            loads.incrementAndGet();
            return order(2L, 1L);
        });

        assertThat(loads).hasValue(2);
        assertThat(afterChange.pks()).containsExactly(2L, 1L);
        // 旧版本缓存已被覆盖
        assertThat(cache.get(1L, 8L, () -> {
            throw new AssertionError("不应重新计算");
        })).isSameAs(afterChange);
    }

    @Test
    @DisplayName("计算抛异常（图有环）时不缓存失败结果")
    void failureIsNotCached() {
        TopoOrderCache cache = new TopoOrderCache();

        assertThatThrownBy(() -> cache.get(1L, 1L, () -> {
            throw new BusinessException(com.bank.cutplan.shared.ErrorCode.E30301);
        })).isInstanceOf(BusinessException.class);

        assertThat(cache.contains(1L)).isFalse();
        // 修好依赖后同版本也能重新算出来（若缓存了失败哨兵这里会继续炸）
        assertThat(cache.get(1L, 1L, () -> order(1L)).pks()).containsExactly(1L);
    }

    @Test
    @DisplayName("不同计划互不影响")
    void plansAreIsolated() {
        TopoOrderCache cache = new TopoOrderCache();

        cache.get(1L, 1L, () -> order(1L));
        cache.get(2L, 1L, () -> order(2L));

        assertThat(cache.size()).isEqualTo(2);
        assertThat(cache.get(1L, 1L, () -> {
            throw new AssertionError("不应重新计算");
        }).pks()).containsExactly(1L);
    }

    @Test
    @DisplayName("容量满时按 LRU 淘汰最久未用的计划，不是清空全部")
    void evictsLeastRecentlyUsed() {
        TopoOrderCache cache = new TopoOrderCache(2);

        cache.get(1L, 1L, () -> order(1L));
        cache.get(2L, 1L, () -> order(2L));
        // 访问 1，让 2 成为最久未用
        cache.get(1L, 1L, () -> {
            throw new AssertionError("不应重新计算");
        });
        cache.get(3L, 1L, () -> order(3L));

        assertThat(cache.size()).isEqualTo(2);
        assertThat(cache.cachedPlanIds()).contains(1L, 3L);
    }

    @Test
    @DisplayName("clear 之后同一版本号也必须重算：运维清缓存不能只是清了个寂寞")
    void clearForcesReload() {
        TopoOrderCache cache = new TopoOrderCache();
        AtomicInteger loads = new AtomicInteger();

        cache.get(1L, 7L, () -> {
            loads.incrementAndGet();
            return order(1L);
        });
        cache.get(2L, 7L, () -> order(2L));
        cache.clear();

        assertThat(cache.size()).isZero();
        assertThat(cache.contains(1L)).isFalse();
        assertThat(cache.get(1L, 7L, () -> {
            loads.incrementAndGet();
            return order(1L);
        }).pks()).containsExactly(1L);
        assertThat(loads).hasValue(2);
    }

    @Test
    @DisplayName("容量参数小于 1 直接拒绝：0 容量缓存在运行期等于每取必算")
    void rejectsNonPositiveCapacity() {
        assertThatThrownBy(() -> new TopoOrderCache(0))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("maxPlans");
    }

    @Test
    @DisplayName("显式失效后必须重算")
    void invalidateForcesReload() {
        TopoOrderCache cache = new TopoOrderCache();
        AtomicInteger loads = new AtomicInteger();

        cache.get(1L, 1L, () -> {
            loads.incrementAndGet();
            return order(1L);
        });
        cache.invalidate(1L);
        cache.get(1L, 1L, () -> {
            loads.incrementAndGet();
            return order(1L);
        });

        assertThat(loads).hasValue(2);
    }
}
