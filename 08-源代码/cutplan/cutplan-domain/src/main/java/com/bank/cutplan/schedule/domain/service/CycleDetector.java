package com.bank.cutplan.schedule.domain.service;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * 依赖环检测（T-S2-02）。
 *
 * <p>加一条 {@code pred → succ} 会不会成环，等价于问「现有图里从 succ 能不能走回 pred」。
 * 判环不做全图遍历：只在新增边的终点起 BFS，命中即停，绝大多数编辑在几步内就结束。
 *
 * <p>错误信息必须带路径。「该依赖会形成循环」这种话术对用户毫无用处——
 * 他真正需要知道的是「你这条边把 A → B → C 这条链闭合了」，否则只能靠猜去删边。
 * 所以这里同时返回路径，供上层拼进 E30302 的 {@code {0}} 占位。
 */
public final class CycleDetector {

    /** 路径展示用的分隔符，与详细设计 §7 的错误信息风格一致。 */
    private static final String ARROW = " → ";

    private final DependencyGraph graph;
    /** 主键 → 展示标签（任务编号）。未提供时退化为主键字符串。 */
    private final Function<Long, String> labeler;

    public CycleDetector(DependencyGraph graph) {
        this(graph, pk -> String.valueOf(pk));
    }

    public CycleDetector(DependencyGraph graph, Function<Long, String> labeler) {
        this.graph = Objects.requireNonNull(graph, "graph");
        this.labeler = Objects.requireNonNull(labeler, "labeler");
    }

    /**
     * 校验新增边 {@code pred → succ} 不成环，成环则抛 E30302 并带完整环路径。
     *
     * <p>自环（pred == succ）不在这里判：它在 {@code Dependency.create} 就被拦下了（E30301），
     * 两处都判会让错误码随调用顺序漂移。
     */
    public void ensureAcyclic(Long pred, Long succ) {
        List<Long> path = cyclePath(pred, succ);
        if (!path.isEmpty()) {
            throw new BusinessException(ErrorCode.E30302, format(path));
        }
    }

    /**
     * 求闭合后的环路径；不成环返回空列表。
     *
     * <p>返回的是完整闭环，首尾同名：{@code [A, B, C, A]}。
     * 只回 {@code [B, C]} 会让用户看不出这条链是从哪断开的。
     */
    public List<Long> cyclePath(Long pred, Long succ) {
        if (Objects.equals(pred, succ)) {
            return List.of(pred, pred);
        }
        if (!graph.reachable(succ, pred)) {
            return List.of();
        }
        List<Long> backbone = graph.shortestPath(succ, pred);
        // backbone = [succ, ..., pred]；前面补上 pred，就得到闭环 pred → succ → ... → pred
        List<Long> cycle = new ArrayList<>(backbone.size() + 1);
        cycle.add(pred);
        cycle.addAll(backbone);
        return cycle;
    }

    /** 把主键路径渲染成 {@code A → B → C → A}。 */
    public String format(List<Long> path) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < path.size(); i++) {
            if (i > 0) {
                sb.append(ARROW);
            }
            sb.append(labeler.apply(path.get(i)));
        }
        return sb.toString();
    }
}
