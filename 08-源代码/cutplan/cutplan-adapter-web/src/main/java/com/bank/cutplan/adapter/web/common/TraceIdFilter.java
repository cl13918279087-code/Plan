package com.bank.cutplan.adapter.web.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * traceId 贯穿过滤器。
 *
 * <p>规则（06-详细设计 §2.6）：
 * <ol>
 *   <li>网关已注入 {@code X-Trace-Id} 则沿用，否则本地生成 32 位无横线 UUID</li>
 *   <li>写入 MDC，日志模板 {@code %X{traceId}} 直接取</li>
 *   <li>响应头回写，便于前后端对账</li>
 *   <li>请求结束必须清理 MDC，否则线程池复用时串号</li>
 * </ol>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class TraceIdFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Trace-Id";
    public static final String MDC_KEY = "traceId";

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String incoming = request.getHeader(HEADER);
        String traceId = (incoming == null || incoming.isBlank())
            ? UUID.randomUUID().toString().replace("-", "")
            : incoming.trim();
        MDC.put(MDC_KEY, traceId);
        response.setHeader(HEADER, traceId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }

    /** 当前 traceId，供非请求线程（异步任务）取用。 */
    public static String current() {
        String v = MDC.get(MDC_KEY);
        return v == null ? "" : v;
    }
}
