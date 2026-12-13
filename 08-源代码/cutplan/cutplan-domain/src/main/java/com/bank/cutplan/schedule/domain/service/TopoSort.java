package com.bank.cutplan.schedule.domain.service;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * 拓扑排序（T-S2-04，Kahn 算法）。
 *
 * <p>正推计算必须按「前置先于后继」的顺序走一遍，否则算到某个节点时它的前置
 * 完成时间还是旧值，整轮重算结果不可信。设计 §5.4.4 定的是**对全图排一次序**，
 * 闭包节点按该序过滤，而不是每次为受影响子集重建子图：全图 Kahn 在
 * 5000 节点 / 15000 边上约 1ms，重建子图的收益抵不上它引入的边界错误。
 *
 * <p>排序结果按计划版本缓存（见 application 层 {@code TopoOrderCache}）：
 * 依赖不变，序就不变。
 *
 * <p>有环时抛 E30301 而不是返回部分序。Kahn 的「排不满」本身就是环的证据，
 * 静默截断会让下游正推拿着半张图算出看似正常的错误排程，这种 bug 在生产上
 * 极难定位。
 */
public final class TopoSort {

    private TopoSort() {
    }

    /**
     * 对全图做 Kahn 拓扑排序。
     *
     * @throws BusinessException E30301 当图存在环（{@code order.size != n}）
     */
    public static TopoOrder of(DependencyGraph graph) {
        Objects.requireNonNull(graph, "graph");
        int n = graph.size();
        int[] indeg = new int[n];
        for (int u = 0; u < n; u++) {
            for (int e = graph.outBegin(u); e < graph.outEnd(u); e++) {
                indeg[graph.outTargetAt(e)]++;
            }
        }

        // 入度为 0 的节点一次性入队。顺序取索引升序，保证同一张图每次排序结果一致，
        // 便于黄金用例比对（Kahn 本身不保证唯一序，稳定序是测试可重复的前提）。
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (int i = 0; i < n; i++) {
            if (indeg[i] == 0) {
                queue.add(i);
            }
        }

        int[] order = new int[n];
        int filled = 0;
        while (!queue.isEmpty()) {
            int u = queue.poll();
            order[filled++] = u;
            for (int e = graph.outBegin(u); e < graph.outEnd(u); e++) {
                int v = graph.outTargetAt(e);
                if (--indeg[v] == 0) {
                    queue.add(v);
                }
            }
        }

        if (filled != n) {
            // E30301 的文案由错误码表固定（设计 §10.2），不拼节点清单；
            // 需要定位时调 stuckNodes()，避免把几千个主键塞进用户可见的错误信息。
            throw new BusinessException(ErrorCode.E30301);
        }
        return TopoOrder.of(graph.pksSnapshot(), order);
    }

    /**
     * 环检测失败后，仍在环内及环下游的任务主键（剩余入度 > 0 的节点）。
     *
     * <p>只用于排障日志与运维定位，不参与业务判断：它同时包含环外的下游节点，
     * 因为 Kahn 剩下来的永远不止环本身。
     */
    public static List<Long> stuckNodes(DependencyGraph graph) {
        int n = graph.size();
        int[] indeg = new int[n];
        for (int u = 0; u < n; u++) {
            for (int e = graph.outBegin(u); e < graph.outEnd(u); e++) {
                indeg[graph.outTargetAt(e)]++;
            }
        }
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (int i = 0; i < n; i++) {
            if (indeg[i] == 0) {
                queue.add(i);
            }
        }
        while (!queue.isEmpty()) {
            int u = queue.poll();
            for (int e = graph.outBegin(u); e < graph.outEnd(u); e++) {
                int v = graph.outTargetAt(e);
                if (--indeg[v] == 0) {
                    queue.add(v);
                }
            }
        }
        List<Long> stuck = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (indeg[i] > 0) {
                stuck.add(graph.pkAt(i));
            }
        }
        return stuck;
    }

    /**
     * 拓扑序结果：索引序 + 主键快照，两者一一对应。
     *
     * <p>返回索引序是给正推计算用的（按下标访问基本类型数组，无装箱）；
     * 主键快照让调用方不必再持有 {@link DependencyGraph}，缓存的只是排序结果本身。
     */
    public static final class TopoOrder {

        private final long[] pks;
        /** {@code order[i]} 是拓扑序第 i 位的节点索引。 */
        private final int[] order;

        private TopoOrder(long[] pks, int[] order) {
            this.pks = pks;
            this.order = order;
        }

        static TopoOrder of(long[] pks, int[] order) {
            return new TopoOrder(pks.clone(), order.clone());
        }

        /** 节点数。 */
        public int size() {
            return order.length;
        }

        /** 拓扑序第 {@code position} 位的节点主键。 */
        public long pkAt(int position) {
            return pks[order[position]];
        }

        /** 拓扑序第 {@code position} 位的图内索引（给正推计算按下标访问数组用）。 */
        public int indexAt(int position) {
            return order[position];
        }

        /** 拓扑序按主键展开。 */
        public List<Long> pks() {
            List<Long> out = new ArrayList<>(order.length);
            for (int i : order) {
                out.add(pks[i]);
            }
            return out;
        }

        /** 索引序的副本，给正推计算直接按下标遍历。 */
        public int[] orderIndexes() {
            return order.clone();
        }

        /** 图内索引 → 主键。 */
        public long pkOfIndex(int index) {
            return pks[index];
        }

        /** 主键在拓扑序中的位置；不在图中返回 -1。 */
        public int positionOf(long pk) {
            for (int i = 0; i < pks.length; i++) {
                if (pks[i] == pk) {
                    for (int pos = 0; pos < order.length; pos++) {
                        if (order[pos] == i) {
                            return pos;
                        }
                    }
                }
            }
            return -1;
        }

        @Override
        public String toString() {
            return "TopoOrder{size=" + order.length + ", order=" + Arrays.toString(order) + '}';
        }
    }
}
