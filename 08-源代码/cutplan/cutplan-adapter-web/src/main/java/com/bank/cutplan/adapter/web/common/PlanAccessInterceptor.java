package com.bank.cutplan.adapter.web.common;

import com.bank.cutplan.plan.domain.PlanRole;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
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
 * <p>设计 §13.1「所有接口默认拒绝」在应用侧落地：任何 {@code /api/v1/plans/{planId}/**}
 * 的请求，调用者必须在 {@code plan_member} 里有该计划的角色；没有记录一律拒绝，
 * 不做「没有成员就当所有人可访问」的兜底——那种兜底在越权评估里等同于没有授权。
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

    private final PlanMemberRepository memberRepository;
    private final Mode mode;
    private final String userHeader;

    public PlanAccessInterceptor(PlanMemberRepository memberRepository, Mode mode,
                                 String userHeader) {
        this.memberRepository = memberRepository;
        this.mode = mode;
        this.userHeader = userHeader;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                             Object handler) {
        if (mode == Mode.OFF) {
            return true;
        }
        Long planId = planIdOf(request);
        if (planId == null) {
            // 不是计划范围接口，交给后续链路
            return true;
        }
        String rawUser = request.getHeader(userHeader);
        long userId = parseUser(rawUser);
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
        LOG.warn("授权拒绝：{} need={}", detail, need);
        throw new BusinessException(ErrorCode.E10003, need);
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

    /** 先读 URI 模板变量（最准），拿不到再按路径正则兜底。 */
    private static Long planIdOf(HttpServletRequest request) {
        Object attr = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (attr instanceof Map<?, ?> vars) {
            Object value = vars.get("planId");
            Long parsed = toLong(value);
            if (parsed != null) {
                return parsed;
            }
        }
        String uri = request.getRequestURI();
        if (uri == null) {
            return null;
        }
        Matcher matcher = PLAN_PATH.matcher(uri);
        return matcher.find() ? toLong(matcher.group(1)) : null;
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
