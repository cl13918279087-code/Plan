package com.bank.cutplan.shared.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 审计动作枚举（T-S2-10）。
 *
 * <p>动作名会直接落库到 {@code audit_log.action}，所以这里的断言是**兼容性契约**：
 * 名字改了，历史日志的语义就断了；新增值不能撞名，否则事后无法按动作筛选。
 * 这类"改成什么样都能跑"的枚举最容易被人顺手改名，必须有用例钉住。
 */
@DisplayName("AuditAction")
class AuditActionTest {

    @Test
    @DisplayName("落库名字是契约：每个动作的模块与动作名逐一对上，不允许随手改名")
    void persistedNamesAreContract() {
        assertThat(AuditAction.RESCHEDULE.module()).isEqualTo("SCHEDULE");
        assertThat(AuditAction.RESCHEDULE.action()).isEqualTo("RESCHEDULE");
        assertThat(AuditAction.UNDO.module()).isEqualTo("SCHEDULE");
        assertThat(AuditAction.UNDO.action()).isEqualTo("UNDO");
        assertThat(AuditAction.BASELINE.module()).isEqualTo("BASELINE");
        assertThat(AuditAction.BASELINE.action()).isEqualTo("BASELINE");
        assertThat(AuditAction.TASK_CHANGE.module()).isEqualTo("TASK");
        assertThat(AuditAction.TASK_CHANGE.action()).isEqualTo("TASK_CHANGE");
        assertThat(AuditAction.IMPORT.module()).isEqualTo("IO");
        assertThat(AuditAction.IMPORT.action()).isEqualTo("IMPORT");
        assertThat(AuditAction.EXPORT.module()).isEqualTo("IO");
        assertThat(AuditAction.EXPORT.action()).isEqualTo("EXPORT");
        // 失败也要留痕：这一条是「谁试图做什么但没成」的唯一出口
        assertThat(AuditAction.REQUEST_FAILED.module()).isEqualTo("SYSTEM");
        assertThat(AuditAction.REQUEST_FAILED.action()).isEqualTo("REQUEST_FAILED");
        // S-39a2：维护页改名（人工改过的姓名要能追溯到谁改的）
        assertThat(AuditAction.USER_CHANGE.module()).isEqualTo("USER");
        assertThat(AuditAction.USER_CHANGE.action()).isEqualTo("USER_CHANGE");
    }

    @Test
    @DisplayName("八个动作齐全，且动作名不重复（重复会让按动作筛选永远分不开两类事件）")
    void allActionsAreDistinct() {
        AuditAction[] all = AuditAction.values();

        assertThat(all).hasSize(8);
        assertThat(Arrays.stream(all).map(AuditAction::action).distinct().count())
            .isEqualTo(all.length);
    }

    @Test
    @DisplayName("模块归属是闭集：只允许 SCHEDULE / BASELINE / TASK / IO / SYSTEM / USER 六个")
    void modulesAreClosedSet() {
        assertThat(Arrays.stream(AuditAction.values()).map(AuditAction::module).distinct())
            .containsExactlyInAnyOrder("SCHEDULE", "BASELINE", "TASK", "IO", "SYSTEM", "USER");
    }
}
