package com.bank.cutplan.application.formula;

import java.math.BigDecimal;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 公式结果进程内缓存（T-S5-02，设计 §5.8.4）。
 *
 * <p>键为 {@code (taskPk, task.version, formulaVersion 组合)}：两者任一变化即自然失效，
 * 不做主动清除。主动清除要求每个变更入口都记得调用，漏一处就是脏数据；
 * 键里带版本则是「不调用也不会错」。
 *
 * <p>为什么不用 Caffeine：本工程当前没有该依赖，而同款需求
 * （{@code TopoOrderCache}）已经用「访问序 LRU + 容量上限」自建过。
 * 为两万条小 Map 引入一个缓存框架，收益不抵配置与依赖成本。
 *
 * <p>TTL 60s 而不是更长：缓存只挡「同一屏反复刷新」这类重复请求，
 * 不是结果存储。超过一分钟的陈旧值没有业务价值，留着只占内存。
 */
public final class FormulaValueCache {

    /** 默认容量，与设计 §5.8.4 一致。 */
    public static final int DEFAULT_CAPACITY = 20000;

    /** 默认存活毫秒数，与设计 §5.8.4 一致。 */
    public static final long DEFAULT_TTL_MILLIS = 60_000L;

    private final int capacity;
    private final long ttlMillis;
    private final Map<String, Entry> entries;

    public FormulaValueCache() {
        this(DEFAULT_CAPACITY, DEFAULT_TTL_MILLIS);
    }

    public FormulaValueCache(int capacity, long ttlMillis) {
        if (capacity < 1 || ttlMillis < 1) {
            throw new IllegalArgumentException("capacity 与 ttlMillis 必须 >= 1");
        }
        this.capacity = capacity;
        this.ttlMillis = ttlMillis;
        // 用普通 LinkedHashMap + put 后手工淘汰：不再继承 HashMap 覆写 removeEldestEntry。
        // 匿名子类里的裸 size() 会与外层/父类同名方法混淆（SpotBugs IA_AMBIGUOUS，High），
        // 而这里只需要「访问序 LRU + 容量上限」，手工淘汰三行就够，语义也更直白。
        this.entries = new LinkedHashMap<>(16, 0.75f, true);
    }

    /**
     * 超出容量就按访问序淘汰最久未用的条目。
     *
     * <p>访问序由 {@code LinkedHashMap(..., true)} 保证：{@code keySet()} 的第一个就是最久未访问的。
     */
    private void evictIfNeeded() {
        while (entries.size() > capacity) {
            Iterator<String> eldest = entries.keySet().iterator();
            if (!eldest.hasNext()) {
                return;
            }
            eldest.next();
            eldest.remove();
        }
    }

    /**
     * 取缓存值；过期视为不存在并顺手清掉。
     *
     * @param key 缓存键
     * @return 结果 Map，未命中返回 {@code null}
     */
    public synchronized Map<String, BigDecimal> get(String key) {
        Entry entry = entries.get(key);
        if (entry == null) {
            return null;
        }
        if (entry.expiresAt < System.currentTimeMillis()) {
            entries.remove(key);
            return null;
        }
        return entry.values;
    }

    /** 写入缓存（同键覆盖）。 */
    public synchronized void put(String key, Map<String, BigDecimal> values) {
        entries.put(key, new Entry(values, System.currentTimeMillis() + ttlMillis));
        evictIfNeeded();
    }

    /** 当前条目数（测试与监控用）。 */
    public synchronized int size() {
        return entries.size();
    }

    /** 清空（配置变更或测试用）。 */
    public synchronized void clear() {
        entries.clear();
    }

    private record Entry(Map<String, BigDecimal> values, long expiresAt) {
    }
}