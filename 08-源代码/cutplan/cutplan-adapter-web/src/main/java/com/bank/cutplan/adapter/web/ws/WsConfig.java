package com.bank.cutplan.adapter.web.ws;

import java.net.URI;
import java.util.Map;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * WebSocket 端点注册（T-S3-11，设计 §7.4：{@code /ws/plan/{planId}}）。
 *
 * <p>用两个 handler 映射同一路径：
 * <ul>
 *   <li>带变量版本 {@code /ws/plan/{planId}}：正规入口，把 planId 从路径取出来</li>
 *   <li>无变量版本 {@code /ws/plan}：真正被 Tomcat 匹配的那条，
 *       由拦截器从 {@code ?planId=} 取——两条都留着是因为浏览器端可能
 *       以任一种形式连接，少一条就会 404，排查成本远大于多写两行</li>
 * </ul>
 *
 * <p>身份取自 {@code X-User-Id} 头，浏览器 WebSocket 无法带头，所以退化用
 * {@code ?userId=} 查询参数。**真正的权限校验在产品侧由网关完成**，
 * 这里只记录身份用于日志与「谁在编辑」提示，不做授权判定——
 * 授权写在 WebSocket 握手里的代码，迟早会与 REST 那份不一致。
 */
@Configuration
@EnableWebSocket
public class WsConfig implements WebSocketConfigurer {

    private final PlanEventWebSocketHandler handler;

    public WsConfig(PlanEventWebSocketHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws/plan/{planId}")
            .addInterceptors(new IdentityInterceptor())
            .setAllowedOriginPatterns("*");
        registry.addHandler(handler, "/ws/plan")
            .addInterceptors(new IdentityInterceptor())
            .setAllowedOriginPatterns("*");
    }

    /** 把手持身份与 planId 归一放进会话属性，handler 不再关心 URL 形态。 */
    static class IdentityInterceptor implements HandshakeInterceptor {

        @Override
        public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                       WebSocketHandler wsHandler, Map<String, Object> attributes) {
            URI uri = request.getURI();
            var params = UriComponentsBuilder.fromUri(uri).build().getQueryParams();
            Long planId = parseLong(firstNonNull(params.getFirst("planId"), pathPlanId(uri.getPath())));
            String userId = firstNonNull(request.getHeaders().getFirst("X-User-Id"),
                params.getFirst("userId"));
            long planIdValue = planId == null ? 0L : planId;
            attributes.put("planId", planIdValue);
            attributes.put("userId", userId == null ? "anonymous" : userId);
            return planId != null && planId > 0;
        }

        @Override
        public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Exception exception) {
            // 无需处理
        }

        /** 从 /ws/plan/123 里取 123；取不到返回 null。 */
        private static String pathPlanId(String path) {
            int idx = path.lastIndexOf('/');
            if (idx < 0 || idx == path.length() - 1) {
                return null;
            }
            String tail = path.substring(idx + 1);
            return tail.chars().allMatch(Character::isDigit) ? tail : null;
        }

        private static String firstNonNull(String a, String b) {
            return a != null && !a.isBlank() ? a : b;
        }

        private static Long parseLong(String text) {
            if (text == null || text.isBlank()) {
                return null;
            }
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }
}