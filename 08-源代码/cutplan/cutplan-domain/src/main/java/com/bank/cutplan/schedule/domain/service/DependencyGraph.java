package com.bank.cutplan.schedule.domain.service;

import com.bank.cutplan.task.domain.model.Dependency;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 依赖图（T-S2-03）：CSR 邻接表 + 反向图，BFS 遍历用位图做标记。
 *
 * <p>为什么要自己写 CSR 而不是用 {@code Map<Long, List<Long>>}：
 * 5000 任务 / 15000 依赖的规模下，后者每次遍历都要走一次哈希 + 一次链表跳转，
 * 缓存命中率极低；重算是编辑后同步走的路径，用户正在等。CSR 把邻接关系压成
 * 两个 int 数组，遍历是顺序读内存。
 *
 * <p>反向图不是"顺便建一下"：加依赖前要判断「从 successor 能不能走回 predecessor」，
 * 删任务要判断「谁依赖我」，这两个问题方向相反。只建正向图就得为每次反向查询
 * 扫全表，正好是 15000 条边乘以节点数。
 *
 * <p>本类不可变：一次重算建一张图，改完依赖重新建。让它可变会引入
 * 「增量维护是否一致」的第二类 bug，而建图本身只有几毫秒。
 */
public final class DependencyGraph {

    /** 索引 → 任务主键。 */
    private final long[] nodePks;
    /** 主键 → 索引。 */
    private final Map<Long, Integer> indexOfPk;

    /** 正向 CSR：节点 i 的出边目标在 {@code adjTarget[offset[i], offset[i+1])}。 */
    private final int[] offset;
    private final int[] adjTarget;

    /** 反向 CSR：节点 i 的入边来源在 {@code revTarget[revOffset[i], revOffset[i+1])}。 */
    private final int[] revOffset;
    private final int[] revTarget;

    /** 出度/入度，拓扑排序与冗余提示都要用。 */
    private final int[] outDegree;
    private final int[] inDegree;

    private DependencyGraph(long[] nodePks, Map<Long, Integer> indexOfPk,
                            int[] offset, int[] adjTarget,
                            int[] revOffset, int[] revTarget) {
        this.nodePks = nodePks;
        this.indexOfPk = indexOfPk;
        this.offset = offset;
        this.adjTarget = adjTarget;
        this.revOffset = revOffset;
        this.revTarget = revTarget;
        this.outDegree = new int[nodePks.length];
        for (int i = 0; i < outDegree.length; i++) {
            outDegree[i] = offset[i + 1] - offset[i];
        }
        this.inDegree = new int[nodePks.length];
        for (int i = 0; i < inDegree.length; i++) {
            inDegree[i] = revOffset[i + 1] - revOffset[i];
        }
    }

    /**
     * 建图。
     *
     * <p>端点不在 {@code taskPks} 里的边直接丢弃：那种边意味着数据已经不一致
     * （任务被删而依赖残留），把它塞进图里只会让后续遍历踩空。
     * 一致性由巡检兜底（I-10），这里选择不让它传播。
     *
     * @param taskPks 计划内任务主键（顺序不重要，内部会建索引）
     * @param deps    计划的全部依赖
     */
    public static DependencyGraph build(Collection<Long> taskPks, List<Dependency> deps) {
        Objects.requireNonNull(taskPks, "taskPks");
        Objects.requireNonNull(deps, "deps");

        int n = taskPks.size();
        long[] pks = new long[n];
        Map<Long, Integer> idx = new HashMap<>(capacityFor(n));
        int k = 0;
        for (Long pk : taskPks) {
            pks[k] = pk;
            idx.put(pk, k);
            k++;
        }

        // 第一遍只数度，第二遍才填，省掉 List<Integer> 装箱
        int[] outDeg = new int[n];
        int[] inDeg = new int[n];
        int usable = 0;
        for (Dependency d : deps) {
            Integer p = idx.get(d.predecessorId());
            Integer s = idx.get(d.successorId());
            if (p == null || s == null) {
                continue;
            }
            outDeg[p]++;
            inDeg[s]++;
            usable++;
        }

        int[] off = prefixSum(outDeg, n);
        int[] radj = prefixSum(inDeg, n);
        int[] target = new int[usable];
        int[] source = new int[usable];
        int[] cursorOut = Arrays.copyOf(off, n);
        int[] cursorIn = Arrays.copyOf(radj, n);

        for (Dependency d : deps) {
            Integer p = idx.get(d.predecessorId());
            Integer s = idx.get(d.successorId());
            if (p == null || s == null) {
                continue;
            }
            target[cursorOut[p]++] = s;
            source[cursorIn[s]++] = p;
        }

        return new DependencyGraph(pks, idx, off, target, radj, source);
    }

    private static int capacityFor(int n) {
        // HashMap 默认 0.75 装载因子，留足余量避免建图时扩容重排
        return n == 0 ? 16 : (int) (n / 0.75f) + 1;
    }

    private static int[] prefixSum(int[] degrees, int n) {
        int[] off = new int[n + 1];
        for (int i = 0; i < n; i++) {
            off[i + 1] = off[i] + degrees[i];
        }
        return off;
    }

    /** 节点数。 */
    public int size() {
        return nodePks.length;
    }

    /** 边数。 */
    public int edgeCount() {
        return adjTarget.length;
    }

    /** 索引 → 主键。 */
    public long pkAt(int index) {
        return nodePks[index];
    }

    /** 全部节点主键的快照，下标即图内索引。 */
    public long[] pksSnapshot() {
        return nodePks.clone();
    }

    /** 主键是否存在图中。 */
    public boolean contains(long pk) {
        return indexOfPk.containsKey(pk);
    }

    /** 主键 → 图内索引；不存在返回 -1。给正推按下标访问时间数组用。 */
    public int indexOf(long pk) {
        Integer i = indexOfPk.get(pk);
        return i == null ? -1 : i;
    }

    /** 出度（该任务的后继个数）。 */
    public int outDegree(long pk) {
        Integer i = indexOfPk.get(pk);
        return i == null ? 0 : outDegree[i];
    }

    /** 入度（该任务的前置个数）。 */
    public int inDegree(long pk) {
        Integer i = indexOfPk.get(pk);
        return i == null ? 0 : inDegree[i];
    }

    /** 某任务的全部后继主键。 */
    public List<Long> successorsOf(long pk) {
        Integer i = indexOfPk.get(pk);
        if (i == null) {
            return List.of();
        }
        List<Long> out = new ArrayList<>(offset[i + 1] - offset[i]);
        for (int e = offset[i]; e < offset[i + 1]; e++) {
            out.add(nodePks[adjTarget[e]]);
        }
        return out;
    }

    /** 某任务的全部前置主键。 */
    public List<Long> predecessorsOf(long pk) {
        Integer i = indexOfPk.get(pk);
        if (i == null) {
            return List.of();
        }
        List<Long> out = new ArrayList<>(revOffset[i + 1] - revOffset[i]);
        for (int e = revOffset[i]; e < revOffset[i + 1]; e++) {
            out.add(nodePks[revTarget[e]]);
        }
        return out;
    }

    /**
     * {@code from} 沿出边能否走到 {@code to}。
     *
     * <p>加依赖前的环检测就是「从 successor 能否走回 predecessor」。
     * BFS 提前退出，命中即返回，理想情况下几步就结束。
     */
    public boolean reachable(long from, long to) {
        Integer src = indexOfPk.get(from);
        Integer dst = indexOfPk.get(to);
        if (src == null || dst == null) {
            return false;
        }
        if (src.intValue() == dst.intValue()) {
            // 自身到自身：零长度路径不算可达，否则任何新增依赖都会被判成环
            return false;
        }
        BitSet seen = new BitSet(nodePks.length);
        seen.set(src);
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        queue.add(src);
        while (!queue.isEmpty()) {
            int u = queue.poll();
            for (int e = offset[u]; e < offset[u + 1]; e++) {
                int v = adjTarget[e];
                if (v == dst) {
                    return true;
                }
                if (!seen.get(v)) {
                    seen.set(v);
                    queue.add(v);
                }
            }
        }
        return false;
    }

    /**
     * 最短路径（按边数），用 BFS 父指针回溯。
     *
     * <p>只用于环检测失败时给用户看路径——「A → B → C → A」比「有环」有用得多。
     * 找不到返回空列表。
     */
    public List<Long> shortestPath(long from, long to) {
        Integer src = indexOfPk.get(from);
        Integer dst = indexOfPk.get(to);
        if (src == null || dst == null) {
            return List.of();
        }
        if (src.equals(dst)) {
            return List.of(from);
        }
        int n = nodePks.length;
        int[] parent = new int[n];
        Arrays.fill(parent, -1);
        boolean[] seen = new boolean[n];
        seen[src] = true;
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        queue.add(src);
        boolean found = false;
        while (!queue.isEmpty() && !found) {
            int u = queue.poll();
            for (int e = offset[u]; e < offset[u + 1]; e++) {
                int v = adjTarget[e];
                if (seen[v]) {
                    continue;
                }
                seen[v] = true;
                parent[v] = u;
                if (v == dst) {
                    found = true;
                    break;
                }
                queue.add(v);
            }
        }
        if (!found) {
            return List.of();
        }
        List<Long> path = new ArrayList<>();
        for (int cur = dst; cur != -1; cur = parent[cur]) {
            path.add(nodePks[cur]);
            if (cur == src) {
                break;
            }
        }
        java.util.Collections.reverse(path);
        return path;
    }

    /**
     * 从若干种子节点沿出边求可达闭包（含种子自身）。
     *
     * <p>重算只动受影响子集，不动整图——这是 P95 ≤3s 的前提。
     * 返回的 {@link BitSet} 按节点索引打标，遍历时用 {@code get(i)} 判定，
     * 比 {@code Set<Long>} 少一层哈希。
     */
    public BitSet closure(Collection<Long> seeds) {
        BitSet marked = new BitSet(nodePks.length);
        if (seeds == null || seeds.isEmpty()) {
            return marked;
        }
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (Long seed : seeds) {
            Integer i = indexOfPk.get(seed);
            if (i != null && !marked.get(i)) {
                marked.set(i);
                queue.add(i);
            }
        }
        while (!queue.isEmpty()) {
            int u = queue.poll();
            for (int e = offset[u]; e < offset[u + 1]; e++) {
                int v = adjTarget[e];
                if (!marked.get(v)) {
                    marked.set(v);
                    queue.add(v);
                }
            }
        }
        return marked;
    }

    /** 便捷重载：单种子闭包。 */
    public BitSet closure(long seed) {
        return closure(List.of(seed));
    }

    // ------------------------------------------------------------------
    // 包内只读视图：给拓扑排序等同类算法用，避免为每条边装箱成 List<Long>。
    // 对外仍然只暴露主键语义的 API，外部模块拿不到索引，也就不会依赖索引稳定。
    // ------------------------------------------------------------------

    /** 节点 {@code i} 的出边区间起点（含）。 */
    int outBegin(int i) {
        return offset[i];
    }

    /** 节点 {@code i} 的出边区间终点（不含）。 */
    int outEnd(int i) {
        return offset[i + 1];
    }

    /** 出边槽位 {@code e} 指向的目标节点索引。 */
    int outTargetAt(int e) {
        return adjTarget[e];
    }

    /** 节点 {@code i} 的入边区间起点（含）。 */
    int inBegin(int i) {
        return revOffset[i];
    }

    /** 节点 {@code i} 的入边区间终点（不含）。 */
    int inEnd(int i) {
        return revOffset[i + 1];
    }

    /** 入边槽位 {@code e} 的来源节点索引。 */
    int inSourceAt(int e) {
        return revTarget[e];
    }

    /** 闭包标记转主键列表（按索引序，即入参任务序）。 */
    public List<Long> pksOf(BitSet marked) {
        List<Long> out = new ArrayList<>(marked.cardinality());
        for (int i = marked.nextSetBit(0); i >= 0; i = marked.nextSetBit(i + 1)) {
            out.add(nodePks[i]);
        }
        return out;
    }
}