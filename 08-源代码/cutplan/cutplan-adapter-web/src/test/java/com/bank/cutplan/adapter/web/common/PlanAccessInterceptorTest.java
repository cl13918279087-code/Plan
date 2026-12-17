package com.bank.cutplan.adapter.web.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bank.cutplan.io.domain.model.ExportJob;
import com.bank.cutplan.io.domain.model.ImportJob;
import com.bank.cutplan.io.domain.repository.ExportJobRepository;
import com.bank.cutplan.io.domain.repository.ImportJobRepository;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanRole;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.repository.TaskRepository;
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
    private PlanRepository plans;
    private TaskRepository tasks;
    private ExportJobRepository exports;
    private ImportJobRepository imports;

    @BeforeEach
    void setUp() {
        members = mock(PlanMemberRepository.class);
        plans = mock(PlanRepository.class);
        // 默认：计划存在。不存在场景由各自用例显式改桩。
        when(plans.findById(anyLong())).thenReturn(Optional.of(mock(Plan.class)));
        tasks = mock(TaskRepository.class);
        exports = mock(ExportJobRepository.class);
        imports = mock(ImportJobRepository.class);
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
    @DisplayName("缺身份头：401 未登录（不是 403 无权限——后者会让前端不引导重新登录）")
    void missingIdentityDenied() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/plans/1024/tasks");

        assertThatThrownBy(() -> interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10002);
    }

    @Test
    @DisplayName("计划不存在：404 计划不存在（不是 403 无权限——用户应刷新列表，不是去申请权限）")
    void nonexistentPlanIsNotFound() {
        when(plans.findById(1024L)).thenReturn(Optional.empty());
        when(members.findRole(1024L, 9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(get("/api/v1/plans/1024/tasks", "9"), new MockHttpServletResponse(), new Object()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E20002);
    }

    @Test
    @DisplayName("审计模式：计划不存在也不阻嗅，交下游 404")
    void auditModePassesThrough() {
        when(members.findRole(1024L, 9L)).thenReturn(Optional.empty());

        assertThat(interceptor(PlanAccessInterceptor.Mode.AUDIT)
            .preHandle(get("/api/v1/plans/1024/tasks", "9"), new MockHttpServletResponse(), new Object()))
            .isTrue();
    }

    @Test
    @DisplayName("非计划范围接口不拦：jobId 反查不到计划就放行，交控制器拒")
    void nonPlanPathIgnored() {
        MockHttpServletRequest request =
            new MockHttpServletRequest("GET", "/api/v1/exports/66/download");

        assertThat(interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object()))
            .isTrue();
    }

    @Test
    @DisplayName("/tasks/{taskPk} 写操作按任务反查计划：非成员拒绝（T-S5-06 越权口子）")
    void taskPathResolvesPlanAndDeniesStranger() {
        when(tasks.findById(5005L)).thenReturn(Optional.of(
            taskIn(1024L)));
        when(members.findRole(1024L, 9L)).thenReturn(Optional.empty());

        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/v1/tasks/5005");
        request.addHeader("X-User-Id", "9");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("taskPk", "5005"));

        assertThatThrownBy(() -> interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
    }

    @Test
    @DisplayName("只读成员改 /tasks/{taskPk}：拒绝（读权限不能改结构）")
    void taskPathViewerCannotWrite() {
        when(tasks.findById(5005L)).thenReturn(Optional.of(
            taskIn(1024L)));
        when(members.findRole(1024L, 9L)).thenReturn(Optional.of(PlanRole.VIEWER));

        MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/api/v1/tasks/5005");
        request.addHeader("X-User-Id", "9");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("taskPk", "5005"));

        assertThatThrownBy(() -> interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
    }

    @Test
    @DisplayName("/imports/{jobId}/apply 按 jobId 反查计划：非成员拒绝")
    void importApplyResolvesPlanAndDeniesStranger() {
        when(imports.findById(77L)).thenReturn(Optional.of(
            ImportJob.create(1024L, "file-token",
                com.bank.cutplan.io.domain.model.ImportStrategy.REPLACE, 9L)));
        when(members.findRole(1024L, 9L)).thenReturn(Optional.empty());

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/imports/77/apply");
        request.addHeader("X-User-Id", "9");

        assertThatThrownBy(() -> interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
    }

    /** 反查用：任意一条属于 planId 的任务。 */
    private static com.bank.cutplan.task.domain.model.Task taskIn(long planId) {
        return com.bank.cutplan.task.domain.model.Task.create(planId,
            com.bank.cutplan.task.domain.model.TaskId.ofSequence(1), "任务",
            null, com.bank.cutplan.task.domain.model.WbsCode.of("1"), 1);
    }

    private PlanAccessInterceptor interceptor(PlanAccessInterceptor.Mode mode) {
        return new PlanAccessInterceptor(members, plans, tasks, exports, imports, mode, "X-User-Id");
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
