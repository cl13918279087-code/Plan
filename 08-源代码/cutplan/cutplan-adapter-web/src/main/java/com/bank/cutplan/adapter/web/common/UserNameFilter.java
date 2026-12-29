package com.bank.cutplan.adapter.web.common;

import com.bank.cutplan.application.user.UserNameService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 网关姓名头透传过滤器（切片 S-39a3，需求 4.15.1）。
 *
 * <p>网关在每个请求上带 {@code X-User-Id} 与 {@code X-User-Name}，这里顺手把「编号 → 姓名」
 * 记一条，界面上的操作人就能显示姓名而不是编号（G-30d-1）。
 *
 * <p>三条口径：
 * <ol>
 *   <li><b>排在 {@link TraceIdFilter} 之后</b>（{@code HIGHEST_PRECEDENCE + 20}）：
 *       这个过滤器可能打日志，日志里要带上本次请求的 traceId 才能和业务日志对上</li>
 *   <li><b>两个头都带才动手</b>：只带编号时落一条空姓名，比没有更糟——界面会显示空白
 *       而不是回落 {@code #编号}</li>
 *   <li><b>任何失败都不阻断请求</b>：记姓名只是顺带，库连不上、姓名脏了都不能让用户
 *       正在做的操作失败；异常只记 warn（带编号，不带姓名以外的头）</li>
 * </ol>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class UserNameFilter extends OncePerRequestFilter {

    public static final String USER_ID_HEADER = "X-User-Id";
    public static final String USER_NAME_HEADER = "X-User-Name";

    private static final Logger log = LoggerFactory.getLogger(UserNameFilter.class);

    private final UserNameService userNameService;

    public UserNameFilter(UserNameService userNameService) {
        this.userNameService = userNameService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String userId = request.getHeader(USER_ID_HEADER);
        String userName = request.getHeader(USER_NAME_HEADER);
        if (userId != null && !userId.isBlank() && userName != null && !userName.isBlank()) {
            try {
                userNameService.captureFromHeaders(userId, userName);
            } catch (RuntimeException ex) {
                // 只记编号：姓名是用户输入，不往日志里抄
                log.warn("记录请求头姓名失败，本次请求继续：userId={}，原因={}",
                    userId.trim(), ex.toString());
            }
        }
        chain.doFilter(request, response);
    }
}
