package com.bank.cutplan.patrol.domain.service;

import com.bank.cutplan.patrol.domain.model.PatrolFinding;
import com.bank.cutplan.patrol.domain.model.PlanTaskStructure;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * WBS 一致性校验（T-S4-08 / I-10）。
 *
 * <p>判据：{@code wbs_code} 必须等于「父的 wbs_code 点当前 sort_no」，根任务的 wbs_code
 * 就是 sort_no。这是编排器重排时写库的口径，巡检按同一口径回算，才能发现绕过编排器
 * 的手工改库、迁移脚本错位、以及重排过程中掉行。
 *
 * <p><b>用父子节点库里的实际 wbs_code 递推，而不是从根重算整棵树</b>：从根重算时，
 * 根上一处偏差会让整棵树全部对不上，巡检报出几千条问题，真正坏掉的那一行反而看不见。
 * 按实际值递推只在「父子关系断掉」的位置报一条，运维可以直接定位。
 */
public final class WbsConsistencyChecker {

    /**
     * 校验单个计划的任务结构。
     *
     * @param planId 计划主键，仅用于回填发现项
     * @param rows   该计划的全部任务结构行（含已软删的会被调用方过滤掉）
     * @return 发现项；空表示该计划结构自洽
     */
    public List<PatrolFinding> check(long planId, List<PlanTaskStructure> rows) {
        List<PatrolFinding> findings = new ArrayList<>();
        Map<Long, PlanTaskStructure> byPk = new HashMap<>();
        List<PlanTaskStructure> checkable = new ArrayList<>();
        for (PlanTaskStructure row : rows) {
            // 主键/编号/排序号缺失的行无法校验，直接当成一条问题报出去：
            // 这类行插进 HashMap 还会把 null 键混进来，让后面的父查找全部失真
            if (!isCheckable(row)) {
                findings.add(PatrolFinding.wbsDrift(planId,
                    "存在主键、编号或排序号缺失的任务行，主键 " + row.taskPk()));
                continue;
            }
            checkable.add(row);
            byPk.put(row.taskPk(), row);
        }
        Map<String, Integer> wbsCount = new HashMap<>();
        for (PlanTaskStructure row : checkable) {
            wbsCount.merge(row.wbsCode() == null ? "" : row.wbsCode(), 1, Integer::sum);
        }
        for (PlanTaskStructure row : checkable) {
            String expected = expectedWbs(row, byPk);
            if (expected == null) {
                findings.add(PatrolFinding.wbsDrift(planId, describeOrphan(row)));
                continue;
            }
            if (!expected.equals(row.wbsCode())) {
                findings.add(PatrolFinding.wbsDrift(planId, "任务 " + row.taskId()
                    + " 的 WBS 为 " + row.wbsCode() + "，按父任务与排序号应为 " + expected));
            }
            int expectedLevel = depthOf(expected);
            if (row.level() != expectedLevel) {
                findings.add(PatrolFinding.wbsDrift(planId, "任务 " + row.taskId()
                    + " 的层级为 " + row.level() + "，按 WBS 深度应为 " + expectedLevel));
            }
            if (wbsCount.getOrDefault(row.wbsCode(), 0) > 1) {
                findings.add(PatrolFinding.wbsDrift(planId, "任务 " + row.taskId()
                    + " 的 WBS 编号 " + row.wbsCode() + " 在本计划内被重复使用"));
            }
        }
        return findings;
    }

    /**
     * 按父任务实际 WBS 推导期望值；父不存在时返回 null。
     *
     * <p>父任务跨计划也算不存在：跨计划挂父会让重排按两个计划的编号各算一遍，永远对不上。
     */
    private String expectedWbs(PlanTaskStructure row, Map<Long, PlanTaskStructure> byPk) {
        if (row.parentPk() == null) {
            return String.valueOf(row.sortNo());
        }
        PlanTaskStructure parent = byPk.get(row.parentPk());
        if (parent == null || parent.planId() != row.planId()) {
            return null;
        }
        return parent.wbsCode() + "." + row.sortNo();
    }

    private String describeOrphan(PlanTaskStructure row) {
        return row.parentPk() == null
            ? "任务 " + row.taskId() + " 没有父任务却无法推导 WBS"
            : "任务 " + row.taskId() + " 的父任务 " + row.parentPk() + " 不存在或不在同一计划";
    }

    private int depthOf(String wbs) {
        int depth = 1;
        for (int i = 0; i < wbs.length(); i++) {
            if (wbs.charAt(i) == '.') {
                depth++;
            }
        }
        return depth;
    }

    /** 供调用方做空值保护；结构行缺关键字段属于数据损坏，按漂移处理。 */
    public static boolean isCheckable(PlanTaskStructure row) {
        return Objects.nonNull(row.taskPk()) && Objects.nonNull(row.taskId())
            && row.sortNo() >= 1;
    }
}