package com.bank.cutplan.patrol.domain.model;

import java.time.Instant;
import java.util.List;

/**
 * 一次日巡检的结果（T-S4-08）。
 *
 * <p>把「扫了多少、错了几条、都是什么」一起交出去：只回一个布尔值无法判断巡检本身
 * 有没有真的跑起来——扫描量为 0 也可能是库连错了。
 *
 * @param checkedAt   巡检时刻
 * @param planCount   参与巡检的计划数
 * @param taskCount   参与巡检的任务行数
 * @param findings    发现的问题；为空即健康
 */
public record PatrolReport(Instant checkedAt, int planCount, int taskCount,
                           List<PatrolFinding> findings) {

    public PatrolReport {
        findings = List.copyOf(findings);
    }

    public boolean healthy() {
        return findings.isEmpty();
    }

    public long count(PatrolFindingType type) {
        return findings.stream().filter(f -> f.type() == type).count();
    }
}