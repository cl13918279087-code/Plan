package com.bank.cutplan.patrol.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.patrol.domain.model.PatrolFinding;
import com.bank.cutplan.patrol.domain.model.PatrolFindingType;
import com.bank.cutplan.patrol.domain.model.PlanTaskStructure;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** WBS 一致性校验（T-S4-08 / I-10）。 */
class WbsConsistencyCheckerTest {

    private static final long PLAN = 7L;

    private final WbsConsistencyChecker checker = new WbsConsistencyChecker();

    @Test
    @DisplayName("结构自洽时零发现")
    void passesForConsistentTree() {
        List<PlanTaskStructure> rows = List.of(
            row(1L, "000001", null, "1", 1, 1),
            row(2L, "000002", null, "2", 2, 1),
            row(3L, "000003", 1L, "1.1", 1, 2),
            row(4L, "000004", 3L, "1.1.1", 1, 3));

        assertThat(checker.check(PLAN, rows)).isEmpty();
    }

    @Test
    @DisplayName("WBS 与父任务+排序号推导不符时报告，且只报坏掉的那一行")
    void reportsDriftWithoutCascading() {
        // 3 号任务被手工改成 1.9，它的子任务仍挂在 1.9 下且自身自洽
        List<PlanTaskStructure> rows = List.of(
            row(1L, "000001", null, "1", 1, 1),
            row(3L, "000003", 1L, "1.9", 1, 2),
            row(4L, "000004", 3L, "1.9.1", 1, 3));

        List<PatrolFinding> findings = checker.check(PLAN, rows);

        assertThat(findings).hasSize(1);
        assertThat(findings.get(0).detail()).contains("000003").contains("1.9").contains("1.1");
    }

    @Test
    @DisplayName("父任务不存在或跨计划时报告，不抛异常")
    void reportsOrphanParent() {
        List<PlanTaskStructure> rows = List.of(
            row(1L, "000001", null, "1", 1, 1),
            row(9L, "000009", 888L, "9.1", 1, 2));

        List<PatrolFinding> findings = checker.check(PLAN, rows);

        assertThat(findings).anySatisfy(f ->
            assertThat(f.detail()).contains("000009").contains("父任务"));
    }

    @Test
    @DisplayName("层级与 WBS 深度不一致时报告")
    void reportsLevelMismatch() {
        List<PlanTaskStructure> rows = List.of(row(3L, "000003", 1L, "1.1", 1, 1),
            row(1L, "000001", null, "1", 1, 1));

        List<PatrolFinding> findings = checker.check(PLAN, rows);

        assertThat(findings).anySatisfy(f ->
            assertThat(f.detail()).contains("000003").contains("层级"));
    }

    @Test
    @DisplayName("同一计划内 WBS 重复时报告")
    void reportsDuplicatedWbs() {
        List<PlanTaskStructure> rows = List.of(
            row(1L, "000001", null, "1", 1, 1),
            row(2L, "000002", null, "1", 2, 1));

        List<PatrolFinding> findings = checker.check(PLAN, rows);

        assertThat(findings).anySatisfy(f ->
            assertThat(f.type()).isEqualTo(PatrolFindingType.WBS_DRIFT));
        assertThat(findings).anySatisfy(f -> assertThat(f.detail()).contains("重复使用"));
    }

    @Test
    @DisplayName("关键字段缺失的行按问题报出，且不影响其余行校验")
    void reportsBrokenRowAndKeepsChecking() {
        List<PlanTaskStructure> rows = List.of(row(1L, "000001", null, "1", 1, 1),
            new PlanTaskStructure(PLAN, null, "000002", null, "2", 2, 1));

        List<PatrolFinding> findings = checker.check(PLAN, rows);

        assertThat(findings).hasSize(1);
        assertThat(findings.get(0).detail()).contains("缺失");
    }

    private PlanTaskStructure row(Long pk, String taskId, Long parentPk, String wbs, int sortNo,
                                  int level) {
        return new PlanTaskStructure(PLAN, pk, taskId, parentPk, wbs, sortNo, level);
    }

    @Test
    @DisplayName("可校验行里 WBS 为 null：报成漂移，且不把 null 当成「同一个编号」重复计数")
    void nullWbsReportedNotCountedAsDuplicate() {
        List<PlanTaskStructure> rows = List.of(
            row(1L, "000001", null, "1", 1, 1),
            row(2L, "000002", null, null, 1, 1));

        List<PatrolFinding> findings = checker.check(PLAN, rows);

        // 2 号按父任务+排序号应为 "1"，库里是 null → 报漂移并给出期望值
        assertThat(findings).anyMatch(f -> f.detail().contains("000002")
            && f.detail().contains("应为 1"));
        // 只有一行 null，不该再额外报一条「编号重复」
        assertThat(findings).noneMatch(f -> f.detail().contains("被重复使用"));
    }
}
