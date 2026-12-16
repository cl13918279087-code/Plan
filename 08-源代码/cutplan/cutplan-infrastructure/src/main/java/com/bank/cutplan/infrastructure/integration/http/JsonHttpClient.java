package com.bank.cutplan.infrastructure.integration.http;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;

/**
 * 外部系统 JSON over HTTP 的公共底座（T-S5-01）。
 *
 * <p>为什么不用 RestTemplate / WebClient：本模块只需要「发一个 JSON、收一个 JSON」，
 * 引框架要为一层薄封装承担版本与自动配置的连带成本；JDK 自带的 {@link HttpClient}
 * 足够，且不引入新的 Bean 生命周期。真正复杂的重试/熔断已经在上层
 * {@code ExternalCallGuard} + {@code CircuitBreaker} 做了，这里不重复。
 *
 * <p>两条硬约定：
 * <ul>
 *   <li>任何网络类异常一律翻 {@code E10006}（依赖服务不可用），绝不把
 *       {@code IOException} 漏出去变成「系统繁忙」——前端要据此提示是哪个外部系统挂了。</li>
 *   <li>包内可见（package-private）：只有本包的三个适配器能用，避免别的模块绕开端口直连。</li>
 * </ul>
 */
final class JsonHttpClient {

    private final HttpClient http;
    private final ObjectMapper mapper;
    private final String baseUrl;
    private final String token;
    private final String systemName;
    private final Duration requestTimeout;

    JsonHttpClient(String baseUrl, String token, String systemName, int connectTimeoutMs,
                   int requestTimeoutMs) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException(systemName + " 的 baseUrl 未配置");
        }
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.token = token;
        this.systemName = systemName;
        this.requestTimeout = Duration.ofMillis(requestTimeoutMs);
        this.http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(connectTimeoutMs))
            .build();
        this.mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    }

    /** GET；对端 404 视为「明确不存在」返回空，其余非 2xx 一律按不可用处理。 */
    Optional<String> get(String path) {
        HttpResponse<String> response = send(request(path).GET().build());
        if (response.statusCode() == 404) {
            return Optional.empty();
        }
        requireSuccess(response);
        return Optional.ofNullable(response.body());
    }

    /** POST；返回响应体（可能为空串）。 */
    String post(String path, String jsonBody, String idempotencyKey) {
        HttpRequest.Builder builder = request(path)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(jsonBody));
        // 幂等键走请求头：对端即使把报文结构改了，去重仍然成立
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            builder.header("Idempotency-Key", idempotencyKey);
        }
        HttpResponse<String> response = send(builder.build());
        requireSuccess(response);
        return response.body();
    }

    ObjectNode newObject() {
        return mapper.createObjectNode();
    }

    String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (IOException e) {
            // 序列化失败是我们自己的对象有问题，不是对端不可用，故不翻 E10006
            throw new IllegalStateException("序列化请求体失败：" + systemName, e);
        }
    }

    ObjectMapper mapper() {
        return mapper;
    }

    String systemName() {
        return systemName;
    }

    private HttpRequest.Builder request(String path) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(baseUrl + path))
            .timeout(requestTimeout)
            .header("Accept", "application/json");
        if (token != null && !token.isBlank()) {
            builder.header("Authorization", "Bearer " + token);
        }
        return builder;
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.E10006, e, systemName);
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.E10006, e, systemName);
        }
    }

    private void requireSuccess(HttpResponse<String> response) {
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            return;
        }
        // 带上状态码与截断的响应体：排查对端 400/500 时，只有「不可用」三个字等于没有信息
        String body = response.body() == null ? "" : response.body();
        if (body.length() > 200) {
            body = body.substring(0, 200) + "…";
        }
        throw new BusinessException(ErrorCode.E10006,
            systemName + " HTTP " + status + (body.isEmpty() ? "" : "：" + body));
    }
}
