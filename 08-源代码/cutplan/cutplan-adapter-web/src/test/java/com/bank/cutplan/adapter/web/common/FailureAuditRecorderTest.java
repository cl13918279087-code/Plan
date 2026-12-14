package com.bank.cutplan.adapter.web.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditEntry;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;

/**
 * 失败审计（T-S4-07）。
 *
 * <p>盯住两件事：失败也要落审计（否则审计链只有「做成了什么」没有「谁没做成」），
 * 以及审计写不进去时不能把用户的原始错误变成 500。
 */
class FailureAuditRecorderTest {

    private final AuditLogRepository auditLogRepository = mock(AuditLogRepository.class);
    private final FailureAuditRecorder recorder = new FailureAuditRecorder(auditLogRepository);

    @Test
    @DisplayName("业务失败：记一条 FAIL 审计，计划 id 从路径里取")
    void recordsFailedRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/plans/1024/baselines");

        recorder.record(request, "1001", ErrorCode.E30220, "该任务已被他人修改，请刷新后重试");

        ArgumentCaptor<AuditEntry> captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogRepository).write(captor.capture());
        AuditEntry entry = captor.getValue();
        assertThat(entry.planId()).isEqualTo(1024L);
        assertThat(entry.operatorId()).isEqualTo(1001L);
        assertThat(entry.result()).isEqualTo(AuditEntry.RESULT_FAIL);
        assertThat(entry.targetType()).isEqualTo("REQUEST");
        assertThat(entry.targetId()).contains("POST").contains("/api/v1/plans/1024/baselines");
        assertThat(entry.beforeData()).containsEntry("code", "E30220");
    }

    @Test
    @DisplayName("匿名请求不记审计：operator_id 必填，强行写会把原始错误盖成 500")
    void anonymousRequestIsNotRecorded() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/plans/1024/baselines");

        recorder.record(request, null, ErrorCode.E30220, "冲突");

        verify(auditLogRepository, never()).write(any());
    }

    @Test
    @DisplayName("与计划无关的请求：计划 id 为空也照记")
    void requestWithoutPlanIsRecorded() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/tasks/1");

        recorder.record(request, "1001", ErrorCode.E30222, "任务不存在");

        ArgumentCaptor<AuditEntry> captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogRepository).write(captor.capture());
        assertThat(captor.getValue().planId()).isNull();
    }

    @Test
    @DisplayName("审计写失败不影响主流程（不能把用户的错误变成 500）")
    void auditFailureDoesNotPropagate() {
        doThrow(new IllegalStateException("审计表缺分区")).when(auditLogRepository).write(any());
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/plans/1024/baselines");

        assertThatCode(() -> recorder.record(request, "1001", ErrorCode.E30220, "冲突"))
            .doesNotThrowAnyException();
    }
}
