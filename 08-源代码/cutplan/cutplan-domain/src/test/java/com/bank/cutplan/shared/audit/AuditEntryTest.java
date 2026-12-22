package com.bank.cutplan.shared.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 审计记录（T-S2-10）。
 *
 * <p>审计表只追加、挂了触发器禁止 UPDATE/DELETE，所以一条记录必须自说自话：
 * 写错了就没有"改一下"的机会，只能再补一条。构造期校验就是最后一道闸。
 *
 * <p>盯三条：动作不能空（空白动作查不出来）、操作人必须真实（0 或负数意味着调用方漏传）、
 * 结果只能是 SUCCESS/FAIL（出现第三种值说明有人想记"部分成功"，那会让统计口径崩掉）。
 */
@DisplayName("AuditEntry")
class AuditEntryTest {

    private static AuditEntry entry(Map<String, Object> before, Map<String, Object> after) {
        return new AuditEntry(1024L, AuditAction.RESCHEDULE, "CHANGE_SET", "CS-88",
            before, after, 1001L, AuditEntry.RESULT_SUCCESS);
    }

    @Test
    @DisplayName("正常构造：九个字段原样带回，两个结果常量取值固定")
    void constructs() {
        AuditEntry audit = entry(Map.of("taskPk", 123), Map.of("plan_start", "2026-12-22T08:00"));

        assertThat(audit.planId()).isEqualTo(1024L);
        assertThat(audit.action()).isEqualTo(AuditAction.RESCHEDULE);
        assertThat(audit.targetType()).isEqualTo("CHANGE_SET");
        assertThat(audit.targetId()).isEqualTo("CS-88");
        assertThat(audit.beforeData()).containsEntry("taskPk", 123);
        assertThat(audit.afterData()).containsEntry("plan_start", "2026-12-22T08:00");
        assertThat(audit.operatorId()).isEqualTo(1001L);
        assertThat(audit.result()).isEqualTo("SUCCESS");
        // 落库取值是契约，改名等于换掉历史日志语义
        assertThat(AuditEntry.RESULT_SUCCESS).isEqualTo("SUCCESS");
        assertThat(AuditEntry.RESULT_FAIL).isEqualTo("FAIL");
    }

    @Test
    @DisplayName("动作为空：拒——没有动作的审计记录事后查不出来")
    void rejectsNullAction() {
        assertThatThrownBy(() -> new AuditEntry(1024L, null, "CHANGE_SET", "CS-88",
            Map.of(), Map.of(), 1001L, AuditEntry.RESULT_SUCCESS))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("动作");
    }

    @Test
    @DisplayName("操作人 0 或负数：拒——这是调用方漏传身份，不是「系统操作」")
    void rejectsNonPositiveOperator() {
        assertThatThrownBy(() -> new AuditEntry(1024L, AuditAction.IMPORT, "PLAN", "1",
            Map.of(), Map.of(), 0L, AuditEntry.RESULT_SUCCESS))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("操作人");
        assertThatThrownBy(() -> new AuditEntry(1024L, AuditAction.IMPORT, "PLAN", "1",
            Map.of(), Map.of(), -7L, AuditEntry.RESULT_SUCCESS))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("操作人");
    }

    @Test
    @DisplayName("结果只认 SUCCESS/FAIL：第三态会让成功失败统计对不上账")
    void rejectsUnknownResult() {
        for (String bad : new String[] {"PARTIAL", "success", "", "  ", null}) {
            assertThatThrownBy(() -> new AuditEntry(1024L, AuditAction.IMPORT, "PLAN", "1",
                Map.of(), Map.of(), 1001L, bad))
                .as("result=%s", bad)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("结果");
        }
    }

    @Test
    @DisplayName("结果 FAIL 也允许落库：失败留痕正是审计的一半价值")
    void acceptsFailResult() {
        AuditEntry failed = new AuditEntry(1024L, AuditAction.REQUEST_FAILED, "PLAN", "1",
            Map.of(), Map.of(), 1001L, AuditEntry.RESULT_FAIL);

        assertThat(failed.result()).isEqualTo(AuditEntry.RESULT_FAIL);
        assertThat(failed.action()).isEqualTo(AuditAction.REQUEST_FAILED);
    }

    @Test
    @DisplayName("与计划无关的操作 planId 可以为 null（如登录类事件）")
    void planIdMayBeNull() {
        AuditEntry noPlan = new AuditEntry(null, AuditAction.EXPORT, "EXPORT", "E-1",
            Map.of(), Map.of(), 1001L, AuditEntry.RESULT_SUCCESS);

        assertThat(noPlan.planId()).isNull();
    }

    @Test
    @DisplayName("前后数据为 null 归一成空 Map，且都是不可变拷贝")
    void dataMapsAreNormalizedAndImmutable() {
        Map<String, Object> before = new HashMap<>();
        before.put("plan_start", "2026-12-22T08:00");

        AuditEntry nullMaps = entry(null, null);
        AuditEntry copied = entry(before, Map.of());
        before.put("plan_start", "改过的值");

        assertThat(nullMaps.beforeData()).isNotNull().isEmpty();
        assertThat(nullMaps.afterData()).isNotNull().isEmpty();
        // 审计写进库之后调用方再改自己的 Map，不能让"记录的内容"跟着变
        assertThat(copied.beforeData()).containsEntry("plan_start", "2026-12-22T08:00");
        assertThatThrownBy(() -> copied.beforeData().put("x", "y"))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> copied.afterData().put("x", "y"))
            .isInstanceOf(UnsupportedOperationException.class);
    }
}
