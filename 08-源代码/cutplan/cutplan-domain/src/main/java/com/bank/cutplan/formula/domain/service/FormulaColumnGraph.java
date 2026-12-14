package com.bank.cutplan.formula.domain.service;

import com.bank.cutplan.formula.domain.model.FormulaAst;
import com.bank.cutplan.formula.domain.model.FormulaAst.Binary;
import com.bank.cutplan.formula.domain.model.FormulaAst.Call;
import com.bank.cutplan.formula.domain.model.FormulaAst.Field;
import com.bank.cutplan.formula.domain.model.FormulaAst.Unary;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 公式列依赖图与环检测（T-S5-02）。
 *
 * <p>为什么在<b>保存配置时</b>查环、运行时不再查：公式列之间的引用是配置，
 * 不是数据。配置期拒掉成环，运行时每个任务每列都跑一次检测，
 * 5000 行 × 10 列就是 5 万次无用功，而这些检查的结论永远不会变。
 *
 * <p>只保留「引用到其他公式列」的边：引用基础字段（工期、进度）不参与拓扑，
 * 否则每一列都依赖同一个基础字段，图上会出现一堆无意义的汇聚点。
 */
public final class FormulaColumnGraph {

    private FormulaColumnGraph() {
    }

    /**
     * 校验并给出求值顺序（被依赖的列排在前面）。
     *
     * @param columns 列键 → 公式 AST
     * @return 拓扑序
     * @throws BusinessException 存在循环引用（E30503），参数为环上的列名序列
     */
    public static List<String> order(Map<String, FormulaAst> columns) {
        Set<String> keys = new LinkedHashSet<>(columns.keySet());
        Map<String, Set<String>> edges = new HashMap<>();
        Map<String, Integer> indegree = new HashMap<>();
        for (String key : keys) {
            indegree.put(key, 0);
        }
        for (Map.Entry<String, FormulaAst> entry : columns.entrySet()) {
            Set<String> refs = new LinkedHashSet<>();
            collect(entry.getValue(), refs);
            refs.retainAll(keys);
            edges.put(entry.getKey(), refs);
            for (String ref : refs) {
                indegree.merge(entry.getKey(), 1, Integer::sum);
                // 边方向：被引用列 → 引用列（先算被引用的）
                edges.computeIfAbsent(ref, k -> new LinkedHashSet<>());
            }
        }
        List<String> ordered = topological(keys, edges, indegree);
        if (ordered.size() == keys.size()) {
            return ordered;
        }
        Set<String> remaining = new LinkedHashSet<>(keys);
        remaining.removeAll(ordered);
        throw new BusinessException(ErrorCode.E30503, String.join(" → ", cyclePath(remaining, edges)));
    }

    private static List<String> topological(Set<String> keys, Map<String, Set<String>> edges,
        Map<String, Integer> indegree) {
        Deque<String> ready = new ArrayDeque<>();
        for (String key : keys) {
            if (indegree.get(key) == 0) {
                ready.add(key);
            }
        }
        List<String> ordered = new ArrayList<>(keys.size());
        Map<String, Integer> degree = new HashMap<>(indegree);
        while (!ready.isEmpty()) {
            String current = ready.poll();
            ordered.add(current);
            for (String next : dependentsOf(current, keys, edges)) {
                int left = degree.merge(next, -1, Integer::sum);
                if (left == 0) {
                    ready.add(next);
                }
            }
        }
        return ordered;
    }

    private static Set<String> dependentsOf(String column, Set<String> keys,
        Map<String, Set<String>> edges) {
        Set<String> dependents = new LinkedHashSet<>();
        for (String key : keys) {
            if (edges.getOrDefault(key, Set.of()).contains(column)) {
                dependents.add(key);
            }
        }
        return dependents;
    }

    /** 从剩余节点里走出一条实际回路，报给用户的必须是列名而不是「有环」三个字。 */
    private static List<String> cyclePath(Set<String> remaining, Map<String, Set<String>> edges) {
        String start = remaining.iterator().next();
        List<String> path = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        String current = start;
        while (current != null) {
            path.add(current);
            if (!visited.add(current)) {
                // 回到已走过的列即闭环，从第一次出现处截断
                int from = path.indexOf(current);
                List<String> cycle = new ArrayList<>(path.subList(from, path.size()));
                cycle.add(current);
                return cycle;
            }
            current = nextWithin(current, remaining, edges);
        }
        return path;
    }

    private static String nextWithin(String column, Set<String> remaining,
        Map<String, Set<String>> edges) {
        for (String candidate : remaining) {
            if (edges.getOrDefault(candidate, Set.of()).contains(column)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 收集公式引用到的全部字段键（校验配置用）。
     *
     * <p>暴露成公开方法而不是让应用层自己再写一份遍历：
     * AST 节点类型一旦新增，遍历逻辑只该有一处。
     *
     * @param ast 语法树
     * @return 字段键集合
     */
    public static Set<String> referencedFields(FormulaAst ast) {
        Set<String> refs = new LinkedHashSet<>();
        collect(ast, refs);
        return refs;
    }

    private static void collect(FormulaAst ast, Set<String> refs) {
        if (ast instanceof Field field) {
            refs.add(field.key());
        } else if (ast instanceof Binary binary) {
            collect(binary.left(), refs);
            collect(binary.right(), refs);
        } else if (ast instanceof Unary unary) {
            collect(unary.operand(), refs);
        } else if (ast instanceof Call call) {
            for (FormulaAst arg : call.args()) {
                collect(arg, refs);
            }
        }
    }
}