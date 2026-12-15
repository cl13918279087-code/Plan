package com.bank.cutplan.adapter.web.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bank.cutplan.plan.domain.PlanRole;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

/**
 * 计划级授权拦截器（T-S5-05）。
 *
 * <p>盯住三件事：默认拒绝（不是成员就不放）、读写分档（只读用户不能改结构）、
 * 基线操作要计划负责人。这三条漏任何一条，越权就成立。
 */
class PlanAccessInterceptorTest {

    private PlanMemberRepository members;

    @BeforeEach
    void setUp() {
        members = mock(PlanMemberRepository.class);
    }

    @Test
    @DisplayName("非成员读：拒绝（默认拒绝，不做全员可读兜底）")
    void nonMemberReadDenied() {
        when(members.findRole(1024L, 9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(get("/api/v1/plans/1024/tasks", "9"), new MockHttpServletResponse(), new Object()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
    }

    @Test
    @DisplayName("只读成员读：放行")
    void viewerReadAllowed() {
        when(members.findRole(1024L, 9L)).thenReturn(Optional.of(PlanRole.VIEWER));

        assertThat(interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(get("/api/v1/plans/1024/tasks", "9"), new MockHttpServletResponse(), new Object()))
            .isTrue();
    }

    @Test
    @DisplayName("只读成员写：拒绝")
    void viewerWriteDenied() {
        when(members.findRole(1024L, 9L)).thenReturn(Optional.of(PlanRole.VIEWER));

        assertThatThrownBy(() -> interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(post("/api/v1/plans/1024/tasks", "9"), new MockHttpServletResponse(), new Object()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
    }

    @Test
    @DisplayName("编辑成员写：放行")
    void editorWriteAllowed() {
        when(members.findRole(1024L, 9L)).thenReturn(Optional.of(PlanRole.EDITOR));

        assertThat(interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(post("/api/v1/plans/1024/tasks", "9"), new MockHttpServletResponse(), new Object()))
            .isTrue();
    }

    @Test
    @DisplayName("编辑成员发基线：拒绝（基线只给负责人）")
    void editorBaselineDenied() {
        when(members.findRole(1024L, 9L)).thenReturn(Optional.of(PlanRole.EDITOR));

        assertThatThrownBy(() -> interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(post("/api/v1/plans/1024/baseline", "9"), new MockHttpServletResponse(), new Object()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
    }

    @Test
    @DisplayName("负责人发基线：放行")
    void ownerBaselineAllowed() {
        when(members.findRole(1024L, 9L)).thenReturn(Optional.of(PlanRole.OWNER));

        assertThat(interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(post("/api/v1/plans/1024/baseline", "9"), new MockHttpServletResponse(), new Object()))
            .isTrue();
    }

    @Test
    @DisplayName("缺身份头：拒绝（网关没注入就是没登录）")
    void missingIdentityDenied() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/plans/1024/tasks");

        assertThatThrownBy(() -> interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
    }

    @Test
    @DisplayName("审计模式：无权限也放行，只记日志（灰度期用）")
    void auditModePassesThrough() {
        when(members.findRole(1024L, 9L)).thenReturn(Optional.empty());

        assertThat(interceptor(PlanAccessInterceptor.Mode.AUDIT)
            .preHandle(get("/api/v1/plans/1024/tasks", "9"), new MockHttpServletResponse(), new Object()))
            .isTrue();
    }

    @Test
    @DisplayName("非计划范围接口不拦（导出按 jobId 查询走服务层校验）")
    void nonPlanPathIgnored() {
        MockHttpServletRequest request =
            new MockHttpServletRequest("GET", "/api/v1/exports/66/download");

        assertThat(interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object()))
            .isTrue();
    }

    private PlanAccessInterceptor interceptor(PlanAccessInterceptor.Mode mode) {
        return new PlanAccessInterceptor(members, mode, "X-User-Id");
    }

    /** 构造带 URI 模板变量的 GET 请求。 */
    private static MockHttpServletRequest get(String uri, String userId) {
        return request("GET", uri, userId);
    }

    /** 构造带 URI 模板变量的 POST 请求。 */
    private static MockHttpServletRequest post(String uri, String userId) {
        return request("POST", uri, userId);
    }

    private static MockHttpServletRequest request(String method, String uri, String userId) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.addHeader("X-User-Id", userId);
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("planId", "1024"));
        return request;
    }
}
