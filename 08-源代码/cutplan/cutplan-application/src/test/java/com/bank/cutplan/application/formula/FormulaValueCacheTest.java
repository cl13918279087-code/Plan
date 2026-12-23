package com.bank.cutplan.application.formula;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 公式结果缓存（T-S5-02，切片 43）。
 *
 * <p>这个类出错的方式都是「静默」的：返回陈旧值、把该留的条目淘汰掉、把过期值当命中，
 * 都不会抛异常，只是让页面上的公式结果悄悄错一格。所以断言只落在三件事上：
 * <b>过期必须当未命中</b>、<b>容量必须封顶</b>、<b>淘汰必须按访问序而不是插入序</b>。
 */
class FormulaValueCacheTest {

    private static Map<String, BigDecimal> values(String key, String value) {
        return Map.of(key, new BigDecimal(value));
    }

    @Test
    @DisplayName("写入后能取到同一份结果")
    void putThenGetReturnsSameValues() {
        FormulaValueCache cache = new FormulaValueCache();

        cache.put("k1", values("f1", "12.5"));

        assertThat(cache.get("k1")).containsEntry("f1", new BigDecimal("12.5"));
        assertThat(cache.get("不存在")).isNull();
    }

    @Test
    @DisplayName("过期条目视为未命中并被移除，不能把陈旧公式值当命中返回")
    void expiredEntryIsMissAndRemoved() throws InterruptedException {
        FormulaValueCache cache = new FormulaValueCache(16, 1L);
        cache.put("k1", values("f1", "1"));
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() <= deadline && cache.get("k1") != null) {
            Thread.sleep(2L);
        }

        assertThat(cache.get("k1")).isNull();
        // 顺手清理：过期条目不能一直占着容量，否则高频刷新的键会把有效条目挤出去
        assertThat(cache.size()).isZero();
    }

    @Test
    @DisplayName("容量封顶，且淘汰按访问序：刚被读过的条目不能被淘汰")
    void evictionDropsLeastRecentlyUsed() {
        FormulaValueCache cache = new FormulaValueCache(2, 60_000L);
        cache.put("a", values("f", "1"));
        cache.put("b", values("f", "2"));

        // 读一次 a：它变成「最近访问」，此后最久未用的是 b
        assertThat(cache.get("a")).isNotNull();
        cache.put("c", values("f", "3"));

        assertThat(cache.size()).isEqualTo(2);
        assertThat(cache.get("b")).isNull();
        assertThat(cache.get("a")).isNotNull();
        assertThat(cache.get("c")).isNotNull();
    }

    @Test
    @DisplayName("持续写入不会让条目数超过容量上限")
    void sizeNeverExceedsCapacity() {
        FormulaValueCache cache = new FormulaValueCache(3, 60_000L);

        for (int i = 0; i < 20; i++) {
            cache.put("k" + i, values("f", String.valueOf(i)));
        }

        assertThat(cache.size()).isEqualTo(3);
        assertThat(cache.get("k19")).isNotNull();
    }

    @Test
    @DisplayName("clear 清空全部条目")
    void clearRemovesEverything() {
        FormulaValueCache cache = new FormulaValueCache();
        cache.put("k1", values("f", "1"));
        cache.put("k2", values("f", "2"));

        cache.clear();

        assertThat(cache.size()).isZero();
        assertThat(cache.get("k1")).isNull();
    }

    @Test
    @DisplayName("容量或 TTL 配成非正数时启动即失败，不留下一个永不失效的缓存")
    void rejectsNonPositiveConfig() {
        assertThatThrownBy(() -> new FormulaValueCache(0, 60_000L))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FormulaValueCache(16, 0L))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
