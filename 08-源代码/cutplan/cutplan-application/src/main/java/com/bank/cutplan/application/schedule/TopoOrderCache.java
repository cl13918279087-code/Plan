package com.bank.cutplan.application.schedule;

import com.bank.cutplan.schedule.domain.service.TopoSort;
import com.bank.cutplan.schedule.domain.service.TopoSort.TopoOrder;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 拓扑序缓存（T-S2-04 配套）。
 *
 * <p>设计 §5.4.4：拓扑序按计划版本号（{@code plan_version}）缓存，任何依赖变更使缓存失效。
 * 版本号是失效的唯一依据——不用「显式失效调用」是因为依赖可能从多个入口变更
 * （加依赖、删依赖、删任务带掉边、导入替换），逐一记得调用失效就是在赌没人漏。
 * 版本自增由数据层保证，这里只比对版本。
 *
 * <p>不用 Spring Cache / Caffeine：这里只有「按 planId 存一份、按版本比对」一个需求，
 * 引入缓存框架会带来配置漂移和序列化要求（{@code TopoOrder} 是基本类型数组，
 * 进程内共享即可，不跨节点）。
 *
 * <p>线程安全：所有方法 {@code synchronized}。缓存的临界区只是几次 map 操作，
 * 真正的建图排序在锁外执行（{@link #get} 先查后算再落），避免 5000 节点排序期间
 * 阻塞其他计划的读取。
 */
public final class TopoOrderCache {

    /** 默认最多缓存多少个计划。单实例并发在线的计划数远小于此值。 */
    public static final int DEFAULT_MAX_PLANS = 64;

    private final int maxPlans;
    /** 访问序 LRU：容量满时淘汰最久未用的计划，而不是清空全部。 */
    private final Map<Long, Entry> entries;

    public TopoOrderCache() {
        this(DEFAULT_MAX_PLANS);
    }

    public TopoOrderCache(int maxPlans) {
        if (maxPlans < 1) {
            throw new IllegalArgumentException("maxPlans 必须 >= 1，实际 " + maxPlans);
        }
        this.maxPlans = maxPlans;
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
        while (entries.size() > maxPlans) {
            Iterator<Long> eldest = entries.keySet().iterator();
            if (!eldest.hasNext()) {
                return;
            }
            eldest.next();
            eldest.remove();
        }
    }

    /**
     * 取计划在给定版本下的拓扑序；版本不符或不存在时用 {@code loader} 重算并缓存。
     *
     * <p>loader 抛异常（例如图有环抛 E30301）时**不缓存**任何东西：
     * 把失败结果缓存下来会让「修好依赖后仍然报环」，这是最典型的脏缓存事故。
     *
     * @param planId      计划主键
     * @param planVersion 该计划当前的依赖图版本（与缓存内的比较）
     * @param loader      建图 + 排序
     */
    public TopoOrder get(long planId, long planVersion, Supplier<TopoOrder> loader) {
        Objects.requireNonNull(loader, "loader");
        synchronized (this) {
            Entry hit = entries.get(planId);
            if (hit != null && hit.planVersion == planVersion) {
                return hit.order;
            }
        }
        TopoOrder computed = loader.get();
        synchronized (this) {
            entries.put(planId, new Entry(planVersion, computed));
            evictIfNeeded();
        }
        return computed;
    }

    /** 显式失效（仅供运维/测试；常规路径靠版本号自然失效）。 */
    public synchronized void invalidate(long planId) {
        entries.remove(planId);
    }

    /** 清空全部缓存。 */
    public synchronized void clear() {
        entries.clear();
    }

    /** 当前缓存的计划数。 */
    public synchronized int size() {
        return entries.size();
    }

    /** 某计划是否已有缓存（不改变 LRU 顺序语义之外的行为，仅测试与观测用）。 */
    public synchronized boolean contains(long planId) {
        return entries.containsKey(planId);
    }

    /** 缓存条目。 */
    private static final class Entry {
        private final long planVersion;
        private final TopoOrder order;

        private Entry(long planVersion, TopoOrder order) {
            this.planVersion = planVersion;
            this.order = order;
        }
    }

    /** 观测用：当前 key 快照（测试断言淘汰顺序）。 */
    synchronized java.util.List<Long> cachedPlanIds() {
        java.util.List<Long> out = new java.util.ArrayList<>(entries.size());
        Iterator<Long> it = entries.keySet().iterator();
        while (it.hasNext()) {
            out.add(it.next());
        }
        return out;
    }
}
