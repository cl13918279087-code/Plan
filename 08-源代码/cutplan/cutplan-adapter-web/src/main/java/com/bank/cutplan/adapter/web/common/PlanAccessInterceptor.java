package com.bank.cutplan.adapter.web.common;

import com.bank.cutplan.io.domain.repository.ExportJobRepository;
import com.bank.cutplan.io.domain.repository.ImportJobRepository;
import com.bank.cutplan.plan.domain.PlanRole;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * 计划级授权拦截器（T-S5-05 安全加固）。
 *
 * <p>设计 §13.1「所有接口默认拒绝」在应用侧落地：请求命中的计划必须是调用者在
 * {@code plan_member} 里担任角色的计划；没有记录一律拒绝，不做「没有成员就当所有人
 * 可访问」的兜底——那种兜底在越权评估里等同于没有授权。
 *
 * <p>计划从哪来（按优先级）：
 * <ol>
 *   <li>路径模板变量 {@code planId}（{@code /plans/{planId}/**}）</li>
 *   <li>路径正则 {@code /api/v1/plans/{n}}</li>
 *   <li>{@code /tasks/{taskPk}/**}：用 taskPk 反查任务的 planId</li>
 *   <li>{@code /exports/{jobId}} 与 {@code /imports/{jobId}/**}：用 jobId 反查 job 的 planId</li>
 * </ol>
 *
 * <p>第三、四条是 T-S5-06 补上的：T-S5-05 只拦了 {@code /plans/**}，而改／删任务、
 * 上锁、增删依赖、应用导入这些接口都在 {@code /tasks/**} 和 {@code /imports/**} 下，
 * 实跑验证陌生人头可以直接改任务——授权范围按路径前缀划就是漏。
 *
 * <p>角色到操作的映射只认 {@link PlanRole} 自带的三档判断：
 * 读操作要成员身份即可；写操作要能改结构；基线发布/撤销要计划负责人。
 * 不在控制器里逐个写判定，是因为接口有二十多个，漏一个就是一个越权口子。
 *
 * <p>三种运行模式（{@code cutplan.security.plan-access}）：
 * <ul>
 *   <li>{@code enforce}：拒绝并返回 403（生产必须用这个）</li>
 *   <li>{@code audit}：放行但打 WARN 审计日志，用于灰度期先摸清影响面</li>
 *   <li>{@code off}：完全不判（仅本地临时排查用）</li>
 * </ul>
 */
public class PlanAccessInterceptor implements HandlerInterceptor {

    private static final Logger LOG = LoggerFactory.getLogger(PlanAccessInterceptor.class);

    /** 兜底从 URI 取 planId：URI 模板变量拿不到时用。 */
    private static final Pattern PLAN_PATH = Pattern.compile("^/api/v1/plans/(\\d+)(?:/|$)");
    /** 资源路径：taskPk 反查 planId。 */
    private static final Pattern TASK_PATH = Pattern.compile("^/api/v1/tasks/(\\d+)(?:/|$)");
    /** 导出 job：jobId 反查 planId（下载、状态查询）。 */
    private static final Pattern EXPORT_PATH = Pattern.compile("^/api/v1/exports/(\\d+)(?:/|$)");
    /** 导入 job：jobId 反查 planId（应用），/api/v1/plans/{planId}/imports 走 PLAN_PATH。 */
    private static final Pattern IMPORT_PATH = Pattern.compile("^/api/v1/imports/(\\d+)(?:/|$)");

    private final PlanMemberRepository memberRepository;
    private final PlanRepository planRepository;
    private final TaskRepository taskRepository;
    private final ExportJobRepository exportJobRepository;
    private final ImportJobRepository importJobRepository;
    private final Mode mode;
    private final String userHeader;

    public PlanAccessInterceptor(PlanMemberRepository memberRepository,
                                 PlanRepository planRepository,
                                 TaskRepository taskRepository,
                                 ExportJobRepository exportJobRepository,
                                 ImportJobRepository importJobRepository,
                                 Mode mode, String userHeader) {
        this.memberRepository = memberRepository;
        this.planRepository = planRepository;
        this.taskRepository = taskRepository;
        this.exportJobRepository = exportJobRepository;
        this.importJobRepository = importJobRepository;
        this.mode = mode;
        this.userHeader = userHeader;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                             Object handler) {
        if (mode == Mode.OFF) {
            return true;
        }
        Long planId = resolvePlanId(request);
        if (planId == null) {
            // 批量锁状态（GET /tasks/locks?taskPks=1,2）路径里没有单个计划、前端也不带 planId：
            // 不单独判就等于匿名可枚举任意任务的持有人姓名（与 L-41 同源，L-41 只修了带 planId 的调用）。
            // 按 taskPks 反查涉及的计划、逐计划判成员，只收紧不放宽。
            return guardTaskLockBatch(request);
        }
        String rawUser = request.getHeader(userHeader);
        long userId = parseUser(rawUser);
        if (userId <= 0 && mode == Mode.ENFORCE) {
            // 没有操作人 ≠ 没有这个计划的权限。前者是“请先登录”，后者是“你无权看别人的计划”；
            // 早先两种情况都抛 E10003，匿名请求会被告知“无该计划的查看权限”，用户得不到重新登录的指引。
            LOG.warn("未认证请求：plan={} method={} path={}",
                planId, request.getMethod(), request.getRequestURI());
            throw new BusinessException(ErrorCode.E10002);
        }
        boolean mutating = isMutating(request.getMethod());
        String need = needOf(request, mutating);

        Optional<PlanRole> role = userId <= 0 ? Optional.empty()
            : memberRepository.findRole(planId, userId);
        boolean allowed = allowed(role.orElse(null), request, mutating);

        if (allowed) {
            return true;
        }
        String detail = String.format("plan=%d user=%s method=%s path=%s role=%s",
            planId, rawUser, request.getMethod(), request.getRequestURI(),
            role.map(Enum::name).orElse("NONE"));
        if (mode == Mode.AUDIT) {
            LOG.warn("授权审计（未拦截）：{} need={}", detail, need);
            return true;
        }
        // 计划本身不存在与「有这个计划但我没权限」是两件事。E-07 实测：打开一个已删除
        // 计划的旧链接，前端收到的是「无该计划的查看权限」，用户会去申请权限而不是刷新列表。
        // 代价是计划编号是否存在对非成员可见（仅数字存在性，无标题/内容），对内网系统可接受。
        if (mode == Mode.ENFORCE && planRepository.findById(planId).isEmpty()) {
            LOG.warn("计划不存在：{} need={}", detail, need);
            throw new BusinessException(ErrorCode.E20002);
        }
        LOG.warn("授权拒绝：{} need={}", detail, need);
        throw new BusinessException(ErrorCode.E10003, need);
    }

    /** 批量锁状态的路径。 */
    private static final String TASK_LOCKS_PATH = "/api/v1/tasks/locks";

    /**
     * 批量锁状态的计划级授权补充：路径与查询串都没有单个 planId 时拦截器原本直接放行，
     * 这里从 {@code taskPks} 反查每个任务所属计划，要求调用者是**所有**涉及计划的成员。
     * 未认证按 E10002；任一计划非成员按 E10003（查看）。解析不出任何计划（空/无有效主键/任务不存在）
     * 维持放行——此时控制器也拿不到任何计划的数据行。
     */
    private boolean guardTaskLockBatch(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null || !TASK_LOCKS_PATH.equals(uri)) {
            return true;
        }
        java.util.Set<Long> planIds = new java.util.LinkedHashSet<>();
        String raw = request.getParameter("taskPks");
        if (raw != null) {
            for (String part : raw.split(",")) {
                Long pk = toLong(part);
                if (pk == null) {
                    continue;
                }
                taskRepository.findById(pk).ifPresent(t -> planIds.add(t.planId()));
            }
        }
        if (planIds.isEmpty()) {
            return true;
        }
        String rawUser = request.getHeader(userHeader);
        long userId = parseUser(rawUser);
        if (userId <= 0) {
            if (mode == Mode.AUDIT) {
                LOG.warn("授权审计（未拦截）：匿名锁批量查询 planIds={}", planIds);
                return true;
            }
            LOG.warn("未认证请求：锁批量查询 path={}", uri);
            throw new BusinessException(ErrorCode.E10002);
        }
        for (Long planId : planIds) {
            if (memberRepository.findRole(planId, userId).isPresent()) {
                continue;
            }
            String detail = String.format("plan=%d user=%s method=%s path=%s role=NONE need=查看",
                planId, rawUser, request.getMethod(), uri);
            if (mode == Mode.AUDIT) {
                LOG.warn("授权审计（未拦截）：{}", detail);
                return true;
            }
            LOG.warn("授权拒绝：{}", detail);
            throw new BusinessException(ErrorCode.E10003, "查看");
        }
        return true;
    }

    private static boolean allowed(PlanRole role, HttpServletRequest request, boolean mutating) {
        if (role == null) {
            return false;
        }
        if (!mutating) {
            return true;
        }
        if (isBaselinePath(request)) {
            return role.canManageBaseline();
        }
        return role.canEditStructure();
    }

    /** 权限点名称，用于错误提示与审计日志。 */
    private static String needOf(HttpServletRequest request, boolean mutating) {
        if (!mutating) {
            return "查看";
        }
        return isBaselinePath(request) ? "基线管理" : "编辑";
    }

    private static boolean isBaselinePath(HttpServletRequest request) {
        return request.getRequestURI() != null && request.getRequestURI().contains("/baseline");
    }

    private static boolean isMutating(String method) {
        return !("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)
            || "OPTIONS".equalsIgnoreCase(method));
    }

    /** 先读 URI 模板变量（最准），拿不到再按路径正则兜底，最后按资源主键反查。 */
    private Long resolvePlanId(HttpServletRequest request) {
        Object attr = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        Map<?, ?> vars = attr instanceof Map<?, ?> m ? m : Map.of();
        Long parsed = toLong(vars.get("planId"));
        if (parsed != null) {
            return parsed;
        }
        String uri = request.getRequestURI();
        if (uri == null) {
            return null;
        }
        Matcher matcher = PLAN_PATH.matcher(uri);
        if (matcher.find()) {
            return toLong(matcher.group(1));
        }
        Long taskPk = toLong(vars.get("taskPk"));
        if (taskPk == null) {
            Matcher m = TASK_PATH.matcher(uri);
            taskPk = m.find() ? toLong(m.group(1)) : null;
        }
        if (taskPk != null) {
            return taskRepository.findById(taskPk)
                .map(t -> t.planId()).orElse(null);
        }
        Matcher exportMatcher = EXPORT_PATH.matcher(uri);
        if (exportMatcher.find()) {
            Long jobId = toLong(exportMatcher.group(1));
            return jobId == null ? null : exportJobRepository.findById(jobId)
                .map(j -> j.planId()).orElse(null);
        }
        Matcher importMatcher = IMPORT_PATH.matcher(uri);
        if (importMatcher.find()) {
            Long jobId = toLong(importMatcher.group(1));
            return jobId == null ? null : importJobRepository.findById(jobId)
                .map(j -> j.planId()).orElse(null);
        }
        // 最后兜底：{@code ?planId=} 查询参数。
        // /tasks/locks 这类「资源集合 + 计划过滤」的接口路径里没有 planId，
        // 只靠上面几条正则就会当成「非计划范围」直接放行——E-06 实测陌生人
        // 能拿到任意计划的全量锁持有者名单。查询参数只能让判定更严，不会放宽，
        // 所以当兜底用是安全的。
        Long fromQuery = toLong(request.getParameter("planId"));
        if (fromQuery != null) {
            return fromQuery;
        }
        return null;
    }

    private static Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static long parseUser(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** 运行模式。 */
    public enum Mode {
        /** 拒绝并返回 403。 */
        ENFORCE,
        /** 放行并记审计日志。 */
        AUDIT,
        /** 不判。 */
        OFF;

        /** 解析配置值，未识别的值一律按最严的 ENFORCE 处理。 */
        public static Mode parse(String value) {
            if (value == null || value.isBlank()) {
                return ENFORCE;
            }
            try {
                return Mode.valueOf(value.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                return ENFORCE;
            }
        }
    }
}
