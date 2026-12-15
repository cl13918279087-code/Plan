package com.bank.cutplan.adapter.web.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 安全响应头过滤器（T-S5-05）。
 *
 * <p>纯 JSON 接口不需要 {@code CSP} 那么重，但这几项必须给：
 * <ul>
 *   <li>{@code X-Content-Type-Options: nosniff}——防止浏览器把 JSON 当脚本猜</li>
 *   <li>{@code X-Frame-Options: DENY}——防点击劫持</li>
 *   <li>{@code Referrer-Policy: no-referrer}——计划号、任务号不进外链 Referer</li>
 *   <li>{@code Cache-Control: no-store}——计划数据不许被中间层缓存</li>
 * </ul>
 *
 * <p>未用 Spring Security，是因为这个系统只做「鉴权在网关、授权在应用」，
 * 引入整套 Security 会带来一堆默认过滤器与调试成本，收益对不上。
 */
public class SecurityHeadersFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Cache-Control", "no-store");
        chain.doFilter(request, response);
    }
}
