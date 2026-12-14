package com.bank.cutplan.adapter.web.common;

import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditAction;
import com.bank.cutplan.shared.audit.AuditEntry;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 失败审计记录器（T-S4-07）。
 *
 * <p>业务失败（乐观锁冲突、编辑锁被占、基线已存在、参数不合法……）也要落审计：
 * 只记成功就等于只记「做了什么」，而追责时要看的是「谁试图做什么但没成」。
 *
 * <p>写入失败只记日志、不往上抛：审计是旁路，写不进去不该把用户的业务异常变成 500，
 * 否则一次审计表缺分区就能让整个系统不可用。
 */
@Component
public class FailureAuditRecorder {

    private static final Logger log = LoggerFactory.getLogger(FailureAuditRecorder.class);

    /** 计划 id 从路径里取：{@code /api/v1/plans/{planId}/...}。 */
    private static final Pattern PLAN_PATH = Pattern.compile("/plans/(\\d+)");

    private static final String USER_HEADER = "X-User-Id";

    private final AuditLogRepository auditLogRepository;

    public FailureAuditRecorder(AuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    /**
     * 记一条失败审计。
     *
     * @param request 当前请求，用来取路径与方法
     * @param userId  操作人（网关注入的用户标识）
     * @param code   被拒绝的错误码
     * @param message 错误文案
     */
    public void record(HttpServletRequest request, String userId, ErrorCode code, String message) {
        try {
            long operatorId = parseUser(userId);
            if (operatorId <= 0) {
                // 审计的 operator_id 必填且必须大于 0，匿名请求记不了，
                // 强行写会抛异常把用户的原始错误盖掉
                return;
            }
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("code", code.name());
            before.put("message", message);
            auditLogRepository.write(new AuditEntry(planIdOf(request), AuditAction.REQUEST_FAILED,
                "REQUEST", request.getMethod() + " " + request.getRequestURI(),
                before, Map.of(), operatorId, AuditEntry.RESULT_FAIL));
        } catch (RuntimeException ex) {
            log.error("失败审计写入异常（不影响原异常传播）", ex);
        }
    }

    /** 从路径里取计划 id；取不到返回 null（与计划无关的请求）。 */
    private static Long planIdOf(HttpServletRequest request) {
        Matcher matcher = PLAN_PATH.matcher(request.getRequestURI());
        if (!matcher.find()) {
            return null;
        }
        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static long parseUser(String userId) {
        if (userId == null || userId.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(userId.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** 用户标识的请求头名（控制器与审计共用一个约定）。 */
    public static String userHeader() {
        return USER_HEADER;
    }
}
