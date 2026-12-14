package com.bank.cutplan.adapter.web.common;

import com.bank.cutplan.shared.audit.AuditContext;
import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * HTTP 侧的审计上下文（T-S4-07）。
 *
 * <p>取值顺序：先取 {@code X-Forwarded-For} 的第一段（经过合法性校验），取不到再用
 * {@code remoteAddr}。两者都可能是代理地址，所以这个 IP 只能作为「操作来源线索」，
 * 不能当鉴权依据——{@code X-Forwarded-For} 是客户端可伪造的。
 *
 * <p>非法值一律返回 null 而不是原样透传：{@code audit_log.operator_ip} 是 inet 列，
 * 一个带端口的字符串就能让整条审计写不进去，把业务事务一起拖垮。
 */
@Component
public class HttpAuditContext implements AuditContext {

    private static final String FORWARDED_HEADER = "X-Forwarded-For";

    @Override
    public String traceId() {
        String traceId = TraceIdFilter.current();
        return traceId == null || traceId.isBlank() ? null : traceId;
    }

    @Override
    public String operatorIp() {
        HttpServletRequest request = currentRequest();
        if (request == null) {
            return null;
        }
        String forwarded = firstForwarded(request.getHeader(FORWARDED_HEADER));
        if (forwarded != null) {
            return forwarded;
        }
        String remote = request.getRemoteAddr();
        return isIpLiteral(remote) ? remote : null;
    }

    private static HttpServletRequest currentRequest() {
        var attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            return servletAttributes.getRequest();
        }
        return null;
    }

    /** 取 XFF 的第一段：格式是「客户端, 代理1, 代理2」，第一段最接近真实来源。 */
    private static String firstForwarded(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        String first = header.split(",")[0].trim();
        return isIpLiteral(first) ? first : null;
    }

    /**
     * 判断是不是字面量 IP。
     *
     * <p>先按字符集过滤再交给 {@link InetAddress}：含字母的串会被当成主机名去做 DNS 解析，
     * 在审计这种高频路径上做一次 DNS 查询是不可接受的延迟（也可能被 DNS 投毒）。
     */
    private static boolean isIpLiteral(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean digit = c >= '0' && c <= '9';
            if (!digit && c != '.' && c != ':') {
                return false;
            }
        }
        try {
            InetAddress.getByName(value);
            return true;
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
