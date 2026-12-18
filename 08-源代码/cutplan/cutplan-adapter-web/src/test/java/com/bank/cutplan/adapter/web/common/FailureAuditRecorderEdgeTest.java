package com.bank.cutplan.adapter.web.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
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
 * 失败审计的脏输入面。
 *
 * <p>审计是旁路：它自己出错不能影响主流程，但也**不能因此把该记的漏记成静默**。
 * 这两条边界（身份串解析、路径数字溢出）正好踩在中间。
 */
@DisplayName("FailureAuditRecorder · 脏输入")
class FailureAuditRecorderEdgeTest {

    private final AuditLogRepository repository = mock(AuditLogRepository.class);
    private final FailureAuditRecorder recorder = new FailureAuditRecorder(repository);

    @Test
    @DisplayName("身份串不是数字：按匿名处理，不记（且不抛）")
    void nonNumericUserIsTreatedAsAnonymous() {
        MockHttpServletRequest request =
            new MockHttpServletRequest("PUT", "/api/v1/plans/1024/tasks/5005");

        recorder.record(request, "abc", ErrorCode.E10003, "无权限");

        verify(repository, never()).write(any());
    }

    @Test
    @DisplayName("身份串带空格：去空格后照常记（网关偶尔会带 padding）")
    void userWithPaddingIsParsed() {
        MockHttpServletRequest request =
            new MockHttpServletRequest("PUT", "/api/v1/plans/1024/tasks/5005");

        recorder.record(request, "  5001  ", ErrorCode.E10003, "无权限");

        ArgumentCaptor<AuditEntry> captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(repository).write(captor.capture());
        assertThat(captor.getValue().operatorId()).isEqualTo(5001L);
        assertThat(captor.getValue().planId()).isEqualTo(1024L);
        assertThat(captor.getValue().result()).isEqualTo(AuditEntry.RESULT_FAIL);
    }

    @Test
    @DisplayName("路径里的计划号溢出 long：计划 id 记 null，但审计本身仍要落（不能整条丢）")
    void overflowingPlanIdFallsBackToNull() {
        MockHttpServletRequest request =
            new MockHttpServletRequest("PUT", "/api/v1/plans/99999999999999999999/tasks");

        recorder.record(request, "5001", ErrorCode.E10005, "系统繁忙");

        ArgumentCaptor<AuditEntry> captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(repository).write(captor.capture());
        assertThat(captor.getValue().planId()).isNull();
        assertThat(captor.getValue().targetId()).contains("99999999999999999999");
    }

    @Test
    @DisplayName("用户标识头名固定为 X-User-Id：控制器与审计共用一个约定，改名即全体失配")
    void userHeaderIsFixed() {
        assertThat(FailureAuditRecorder.userHeader()).isEqualTo("X-User-Id");
    }
}