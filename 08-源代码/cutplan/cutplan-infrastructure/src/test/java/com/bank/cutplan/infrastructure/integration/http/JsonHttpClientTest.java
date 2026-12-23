package com.bank.cutplan.infrastructure.integration.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * JSON over HTTP 底座（T-S5-01）。
 *
 * <p>这一层只有两条硬约定，但两条都不能错：
 * <ul>
 *   <li><b>任何网络类异常一律翻 {@code E10006}</b>：前端要据此提示「哪个外部系统挂了」。
 *       漏一个 {@code IOException} 出去，用户看到的就是「系统繁忙」，排查时无从下手。</li>
 *   <li><b>序列化失败不翻 E10006</b>：那是我们自己的对象有问题，不是对端不可用。
 *       归错类会把「代码 Bug」误报成「外部依赖故障」，把值班的人引到错误的方向。</li>
 * </ul>
 *
 * <p>用本机 {@link HttpServer} 作桩，不需要真实对端。
 */
@DisplayName("JsonHttpClient")
class JsonHttpClientTest {

    private HttpServer server;
    private String baseUrl;
    /** 记录每次请求的方法、路径与关键头，供断言。 */
    private final List<Map<String, String>> seen = new ArrayList<>();

    @BeforeEach
    void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            Map<String, String> record = new ConcurrentHashMap<>();
            record.put("method", exchange.getRequestMethod());
            record.put("path", path);
            record.put("idempotency", String.valueOf(
                exchange.getRequestHeaders().getFirst("Idempotency-Key")));
            record.put("auth", String.valueOf(
                exchange.getRequestHeaders().getFirst("Authorization")));
            seen.add(record);

            switch (path) {
                case "/missing" -> respond(exchange, 404, "");
                case "/boom" -> respond(exchange, 500, "内部错误");
                case "/empty" -> respond(exchange, 200, "");
                case "/long-error" -> respond(exchange, 502, "错".repeat(300));
                case "/boom-empty" -> respond(exchange, 500, "");
                case "/slow" -> {
                    try {
                        Thread.sleep(3000);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    respond(exchange, 200, "{}");
                }
                default -> respond(exchange, 200, "{\"ok\":true}");
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopStub() {
        server.stop(0);
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status,
                                String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private JsonHttpClient client(String url) {
        return new JsonHttpClient(url, "tok-1", "变更单系统", 1000, 2000);
    }

    @Test
    @DisplayName("baseUrl 为空：构造即拒，错误信息带上是谁没配（否则只看到 NPE）")
    void blankBaseUrlRejected() {
        assertThatThrownBy(() -> client(null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("变更单系统");
        assertThatThrownBy(() -> client("  "))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("baseUrl");
    }

    @Test
    @DisplayName("baseUrl 末尾斜杠被去掉：拼路径不会出现 //（有些网关会因此 404）")
    void trailingSlashNormalised() {
        JsonHttpClient withSlash = client(baseUrl + "/");

        assertThat(withSlash.get("/change-tickets/1")).isPresent();

        assertThat(seen.get(0).get("path")).isEqualTo("/change-tickets/1");
    }

    @Test
    @DisplayName("GET 带 Bearer 令牌；404 视为「明确不存在」返回空而不是异常")
    void getAndNotFound() {
        JsonHttpClient c = client(baseUrl);

        assertThat(c.get("/thing")).contains("{\"ok\":true}");
        assertThat(c.get("/missing")).isEmpty();
        // 令牌要带上，否则对端一律 401，排查起来像「对方挂了」
        assertThat(seen.get(0).get("auth")).isEqualTo("Bearer tok-1");
    }

    @Test
    @DisplayName("非 2xx（除 404）：翻 E10006 且带状态码与响应体，不能只说「不可用」")
    void nonSuccessBecomesE10006() {
        JsonHttpClient c = client(baseUrl);

        assertThatThrownBy(() -> c.get("/boom"))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                BusinessException be = (BusinessException) e;
                assertThat(be.code()).isEqualTo(ErrorCode.E10006);
                assertThat(be.renderMessage()).contains("500").contains("内部错误");
            });
    }

    @Test
    @DisplayName("POST：幂等键走请求头；没有幂等键时不发该头（不能发一个空字符串）")
    void postCarriesIdempotencyKey() {
        JsonHttpClient c = client(baseUrl);

        c.post("/write", "{\"a\":1}", "idem-9");
        c.post("/write", "{\"a\":1}", null);

        assertThat(seen.get(0).get("idempotency")).isEqualTo("idem-9");
        // 头缺失时 HttpServer 读到 "null" 字面量，正好证明我们没有发空头
        assertThat(seen.get(1).get("idempotency")).isEqualTo("null");
    }

    @Test
    @DisplayName("POST 返回空体：原样返回空串，不当成失败")
    void postEmptyBody() {
        JsonHttpClient c = client(baseUrl);

        assertThat(c.post("/empty", "{}", null)).isEmpty();
    }

    @Test
    @DisplayName("write 正常序列化；失败时翻 IllegalStateException（不能翻 E10006，那是误报外部故障）")
    void writeSerialisesAndFailsLoudly() {
        JsonHttpClient c = client(baseUrl);

        ObjectNode node = c.newObject().put("k", "v");
        assertThat(c.write(node)).contains("\"k\"");

        Object selfReferencing = new Object() {
            @SuppressWarnings("unused")
            public Object getSelf() {
                return this;
            }
        };
        assertThatThrownBy(() -> c.write(selfReferencing))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("序列化");
    }

    @Test
    @DisplayName("非 2xx 且响应体为空：异常里只有状态码，不出现「HTTP 500：」这种空冒号")
    void nonSuccessWithoutBody() {
        JsonHttpClient c = client(baseUrl);

        assertThatThrownBy(() -> c.get("/boom-empty"))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                String msg = ((BusinessException) e).renderMessage();
                assertThat(msg).contains("HTTP 500");
                // 空响应体时不能留下「HTTP 500：」这种空冒号
                assertThat(msg).doesNotContain("500：");
                assertThat(msg).doesNotEndWith("：");
            });
    }

    @Test
    @DisplayName("错误响应体过长时截断到 200 字：整段塞进异常会把日志刷爆")
    void longErrorBodyTruncated() {
        JsonHttpClient c = client(baseUrl);

        assertThatThrownBy(() -> c.get("/long-error"))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                String msg = ((BusinessException) e).renderMessage();
                assertThat(msg).contains("502").contains("…");
                // 只留 200 字原文 + 省略号，不能把 300 字全带出来
                assertThat(msg).doesNotContain("错".repeat(201));
            });
    }

    @Test
    @DisplayName("连不上对端：翻 E10006（不能漏 IOException 出去变成「系统繁忙」）")
    void connectionFailureBecomesE10006() throws IOException {
        // 先占一个端口再释放，确保这个端口上没人监听
        int freePort;
        try (java.net.ServerSocket probe = new java.net.ServerSocket(0)) {
            freePort = probe.getLocalPort();
        }
        JsonHttpClient c = new JsonHttpClient("http://127.0.0.1:" + freePort, null, "巡检系统",
            300, 800);

        assertThatThrownBy(() -> c.get("/anything"))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).code())
                .isEqualTo(ErrorCode.E10006));
    }

    @Test
    @DisplayName("线程被中断：翻 E10006 并保留中断标记（吞掉中断会让上层取消失效）")
    void interruptionKeepsFlag() throws Exception {
        JsonHttpClient c = new JsonHttpClient(baseUrl, null, "巡检系统", 2000, 5000);
        java.util.concurrent.atomic.AtomicReference<Throwable> caught =
            new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean flagKept =
            new java.util.concurrent.atomic.AtomicBoolean();

        Thread worker = new Thread(() -> {
            try {
                c.get("/slow");
            } catch (Throwable t) {
                caught.set(t);
                flagKept.set(Thread.currentThread().isInterrupted());
            }
        });
        worker.start();
        Thread.sleep(300);
        worker.interrupt();
        worker.join(6000);

        assertThat(caught.get()).isInstanceOf(BusinessException.class);
        assertThat(((BusinessException) caught.get()).code()).isEqualTo(ErrorCode.E10006);
        assertThat(flagKept).isTrue();
    }

    @Test
    @DisplayName("systemName / mapper 暴露给适配器：错误文案靠它标明是哪个系统")
    void exposesSystemNameAndMapper() {
        JsonHttpClient c = client(baseUrl);

        assertThat(c.systemName()).isEqualTo("变更单系统");
        assertThat(c.mapper()).isNotNull();
    }
}