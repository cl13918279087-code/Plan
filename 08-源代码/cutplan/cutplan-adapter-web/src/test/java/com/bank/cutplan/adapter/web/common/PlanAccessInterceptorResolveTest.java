package com.bank.cutplan.adapter.web.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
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
 * 授权拦截器的「旁路」分支。
 *
 * <p>正例反例在 {@link PlanAccessInterceptorTest} 已覆盖；这里补的是
 * 计划从哪来的最后两条兜底（导出 job、查询参数）、身份串解析失败、
 * 以及 OFF 模式与 Mode.parse 的兜底方向。
 *
 * <p>为什么这些分支值得单独钉：它们都是「解析失败就放行」的形状——
 * 一旦判定错方向，等于把授权关掉。
 */
@DisplayName("PlanAccessInterceptor · 解析与模式兜底")
class PlanAccessInterceptorResolveTest {

    private PlanMemberRepository members;
    private PlanRepository plans;
    private TaskRepository tasks;
    private ExportJobRepository exports;
    private ImportJobRepository imports;

    @BeforeEach
    void setUp() {
        members = mock(PlanMemberRepository.class);
        plans = mock(PlanRepository.class);
        when(plans.findById(anyLong())).thenReturn(Optional.of(mock(Plan.class)));
        tasks = mock(TaskRepository.class);
        exports = mock(ExportJobRepository.class);
        imports = mock(ImportJobRepository.class);
    }

    private PlanAccessInterceptor interceptor(PlanAccessInterceptor.Mode mode) {
        return new PlanAccessInterceptor(members, plans, tasks, exports, imports, mode, "X-User-Id");
    }

    private static MockHttpServletRequest req(String method, String uri) {
        return new MockHttpServletRequest(method, uri);
    }

    @Test
    @DisplayName("OFF 模式：连身份都不看，直接放行（仅本地排查用，生产不许开）")
    void offModePassesEverything() {
        MockHttpServletRequest request = req("DELETE", "/api/v1/plans/1024/tasks");

        assertThat(interceptor(PlanAccessInterceptor.Mode.OFF)
            .preHandle(request, new MockHttpServletResponse(), new Object())).isTrue();
        assertThat(members.findRole(1024L, 9L)).isEmpty();
    }

    @Test
    @DisplayName("?planId= 兜底：/tasks/locks 这类集合接口没有路径 planId，陌生人仍被拒（E-06）")
    void queryPlanIdFallbackDeniesStranger() {
        when(members.findRole(1024L, 9L)).thenReturn(Optional.empty());
        MockHttpServletRequest request = req("GET", "/api/v1/tasks/locks");
        request.addParameter("planId", "1024");
        request.addHeader("X-User-Id", "9");

        assertThatThrownBy(() -> interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
    }

    private static com.bank.cutplan.task.domain.model.Task taskOf(long planId) {
        return com.bank.cutplan.task.domain.model.Task.create(planId,
            com.bank.cutplan.task.domain.model.TaskId.ofSequence(1), "任务",
            null, com.bank.cutplan.task.domain.model.WbsCode.of("1"), 1);
    }

    @Test
    @DisplayName("批量锁状态：不带 planId 也按 taskPks 反查计划，陌生人被拒（E10003）")
    void lockBatchDeniesStrangerWithoutPlanId() {
        when(tasks.findById(7L)).thenReturn(Optional.of(taskOf(1024L)));
        when(members.findRole(1024L, 9L)).thenReturn(Optional.empty());
        MockHttpServletRequest request = req("GET", "/api/v1/tasks/locks");
        request.addParameter("taskPks", "7");
        request.addHeader("X-User-Id", "9");

        assertThatThrownBy(() -> interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
    }

    @Test
    @DisplayName("批量锁状态：匿名查询 E10002，且不去查成员表")
    void lockBatchRejectsAnonymous() {
        when(tasks.findById(7L)).thenReturn(Optional.of(taskOf(1024L)));
        MockHttpServletRequest request = req("GET", "/api/v1/tasks/locks");
        request.addParameter("taskPks", "7");

        assertThatThrownBy(() -> interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10002);
        verifyNoInteractions(members);
    }

    @Test
    @DisplayName("批量锁状态：跨两个计划的 pks，只在其中一个有角色仍被拒")
    void lockBatchRequiresMembershipOfEveryPlan() {
        when(tasks.findById(7L)).thenReturn(Optional.of(taskOf(1024L)));
        when(tasks.findById(8L)).thenReturn(Optional.of(taskOf(2048L)));
        when(members.findRole(1024L, 9L)).thenReturn(Optional.of(PlanRole.VIEWER));
        when(members.findRole(2048L, 9L)).thenReturn(Optional.empty());
        MockHttpServletRequest request = req("GET", "/api/v1/tasks/locks");
        request.addParameter("taskPks", "7,8");
        request.addHeader("X-User-Id", "9");

        assertThatThrownBy(() -> interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
    }

    @Test
    @DisplayName("批量锁状态：同计划成员放行；任务不存在/无有效主键时不误拒")
    void lockBatchAllowsMemberAndIgnoresUnknownPks() {
        when(tasks.findById(7L)).thenReturn(Optional.of(taskOf(1024L)));
        when(tasks.findById(8L)).thenReturn(Optional.empty());
        when(members.findRole(1024L, 9L)).thenReturn(Optional.of(PlanRole.VIEWER));

        MockHttpServletRequest ok = req("GET", "/api/v1/tasks/locks");
        ok.addParameter("taskPks", "7,8,abc");
        ok.addHeader("X-User-Id", "9");
        assertThat(interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(ok, new MockHttpServletResponse(), new Object())).isTrue();

        MockHttpServletRequest none = req("GET", "/api/v1/tasks/locks");
        none.addParameter("taskPks", "abc");
        assertThat(interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(none, new MockHttpServletResponse(), new Object())).isTrue();
    }

    @Test
    @DisplayName("?planId= 非数字：当作没有计划范围，放行交控制器（不能因解析失败而误判成越权）")
    void nonNumericQueryPlanIdIsIgnored() {
        MockHttpServletRequest request = req("GET", "/api/v1/tasks/locks");
        request.addParameter("planId", "abc");

        assertThat(interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object())).isTrue();
    }

    @Test
    @DisplayName("/exports/{jobId}：按 job 反查计划，陌生人下载被拒")
    void exportJobResolvesPlan() {
        when(exports.findById(88L)).thenReturn(Optional.of(
            ExportJob.create(1024L, 5L, 9L)));
        when(members.findRole(1024L, 9L)).thenReturn(Optional.empty());
        MockHttpServletRequest request = req("GET", "/api/v1/exports/88/download");
        request.addHeader("X-User-Id", "9");

        assertThatThrownBy(() -> interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
    }

    @Test
    @DisplayName("/imports/{jobId}：job 存在则按计划判权；成员放行")
    void importJobResolvesPlanAndAllowsMember() {
        when(imports.findById(77L)).thenReturn(Optional.of(
            ImportJob.create(1024L, "file-token",
                com.bank.cutplan.io.domain.model.ImportStrategy.REPLACE, 9L)));
        when(members.findRole(1024L, 9L)).thenReturn(Optional.of(PlanRole.EDITOR));
        MockHttpServletRequest request = req("POST", "/api/v1/imports/77/apply");
        request.addHeader("X-User-Id", "9");

        assertThat(interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object())).isTrue();
    }

    @Test
    @DisplayName("身份头是乱码/空白：按未登录 401 处理，而不是当成 0 号用户去查成员表")
    void malformedIdentityIsUnauthenticated() {
        for (String bad : new String[] {"abc", "  ", ""}) {
            MockHttpServletRequest request = req("GET", "/api/v1/plans/1024/tasks");
            request.addHeader("X-User-Id", bad);

            assertThatThrownBy(() -> interceptor(PlanAccessInterceptor.Mode.ENFORCE)
                .preHandle(request, new MockHttpServletResponse(), new Object()))
                .as("身份头=[%s] 应视为未登录", bad)
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", ErrorCode.E10002);
        }
    }

    @Test
    @DisplayName("HEAD/OPTIONS 不算写操作：只读成员也放行")
    void headAndOptionsAreReadOnly() {
        when(members.findRole(1024L, 9L)).thenReturn(Optional.of(PlanRole.VIEWER));

        for (String method : new String[] {"HEAD", "OPTIONS"}) {
            MockHttpServletRequest request = new MockHttpServletRequest(method, "/api/v1/plans/1024/tasks");
            request.addHeader("X-User-Id", "9");
            request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE,
                Map.of("planId", "1024"));

            assertThat(interceptor(PlanAccessInterceptor.Mode.ENFORCE)
                .preHandle(request, new MockHttpServletResponse(), new Object()))
                .as("%s 不应被判成写操作", method).isTrue();
        }
    }

    @Test
    @DisplayName("URI 模板变量里 taskPk 非数字：退回正则解析，仍能定位计划并拒绝陌生人")
    void nonNumericTaskPkVarFallsBackToRegex() {
        when(tasks.findById(5005L)).thenReturn(Optional.of(
            com.bank.cutplan.task.domain.model.Task.create(1024L,
                com.bank.cutplan.task.domain.model.TaskId.ofSequence(1), "任务",
                null, com.bank.cutplan.task.domain.model.WbsCode.of("1"), 1)));
        when(members.findRole(1024L, 9L)).thenReturn(Optional.empty());
        MockHttpServletRequest request = req("PATCH", "/api/v1/tasks/5005");
        request.addHeader("X-User-Id", "9");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE,
            Map.of("taskPk", "not-a-number"));

        assertThatThrownBy(() -> interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
    }

    @Test
    @DisplayName("ENFORCE：导出 job 反查不到计划 → 放行且不查成员表（交控制器 404，不是越权读取）")
    void unresolvableExportJobIsPassedThrough() {
        when(exports.findById(777L)).thenReturn(Optional.empty());
        MockHttpServletRequest request = req("GET", "/api/v1/exports/777/download");
        request.addHeader("X-User-Id", "9");

        boolean pass = interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object());

        assertThat(pass).as("job 不存在时无计划可判，必须交给控制器出 404").isTrue();
        verifyNoInteractions(members);
    }

    @Test
    @DisplayName("ENFORCE：导入 job 反查不到计划 → 放行且不查成员表（否则会成 500 或误报无权）")
    void unresolvableImportJobIsPassedThrough() {
        when(imports.findById(888L)).thenReturn(Optional.empty());
        MockHttpServletRequest request = req("POST", "/api/v1/imports/888/apply");
        request.addHeader("X-User-Id", "9");

        boolean pass = interceptor(PlanAccessInterceptor.Mode.ENFORCE)
            .preHandle(request, new MockHttpServletResponse(), new Object());

        assertThat(pass).isTrue();
        verifyNoInteractions(members);
    }

    @Test
    @DisplayName("AUDIT + 匿名写请求：不报 401，也不拿 0 号用户去查成员表，只记审计")
    void auditModeAnonymousWriteIsLoggedNotResolved() {
        MockHttpServletRequest request = req("PATCH", "/api/v1/plans/9/tasks");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("planId", "9"));

        boolean pass = interceptor(PlanAccessInterceptor.Mode.AUDIT)
            .preHandle(request, new MockHttpServletResponse(), new Object());

        assertThat(pass).as("灰度期只观不打，不能把线上流量打成 401").isTrue();
        verifyNoInteractions(members, plans);
    }

    @Test
    @DisplayName("Mode.parse：空/空白/未识别一律落到最严的 ENFORCE")
    void modeParseFailsClosed() {
        assertThat(PlanAccessInterceptor.Mode.parse(null)).isEqualTo(PlanAccessInterceptor.Mode.ENFORCE);
        assertThat(PlanAccessInterceptor.Mode.parse("  ")).isEqualTo(PlanAccessInterceptor.Mode.ENFORCE);
        assertThat(PlanAccessInterceptor.Mode.parse("typo"))
            .as("配置写错必须变严，不能静默变宽松").isEqualTo(PlanAccessInterceptor.Mode.ENFORCE);
        assertThat(PlanAccessInterceptor.Mode.parse(" audit ")).isEqualTo(PlanAccessInterceptor.Mode.AUDIT);
        assertThat(PlanAccessInterceptor.Mode.parse("off")).isEqualTo(PlanAccessInterceptor.Mode.OFF);
    }
}