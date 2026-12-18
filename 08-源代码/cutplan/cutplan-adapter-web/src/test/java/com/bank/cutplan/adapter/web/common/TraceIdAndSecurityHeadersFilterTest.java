package com.bank.cutplan.adapter.web.common;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * traceId 穿过请求 + 安全响应头两件「一路顺风也要写」的小事。
 *
 * <p>它们不出错时没人看，出错时是排障的第一现场：traceId 串号会让两个请求的日志
 * 混成一条，缺 nosniff 会被等保测评直接判不符合。
 */
@DisplayName("TraceIdFilter / SecurityHeadersFilter")
class TraceIdAndSecurityHeadersFilterTest {

    private final TraceIdFilter traceIdFilter = new TraceIdFilter();
    private final SecurityHeadersFilter headersFilter = new SecurityHeadersFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    @DisplayName("网关带了 traceId：沿用原值（去空格）并回写响应头")
    void reusesIncomingTraceId() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/plans");
        req.addHeader(TraceIdFilter.HEADER, "  gw-abc-123  ");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        String[] seenInChain = new String[1];
        FilterChain chain = (request, response) -> seenInChain[0] = TraceIdFilter.current();

        traceIdFilter.doFilter(req, resp, chain);

        assertThat(seenInChain[0]).as("链路里头要能读到同一个 traceId").isEqualTo("gw-abc-123");
        assertThat(resp.getHeader(TraceIdFilter.HEADER)).isEqualTo("gw-abc-123");
        assertThat(TraceIdFilter.current()).as("请求结束必须清理 MDC，否则线程池复用会串号").isEmpty();
    }

    @Test
    @DisplayName("没带 traceId：本地生成 32 位无横线，且响应头与 MDC 一致")
    void generatesLocalTraceId() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/plans");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        String[] seenInChain = new String[1];
        FilterChain chain = (request, response) -> seenInChain[0] = TraceIdFilter.current();

        traceIdFilter.doFilter(req, resp, chain);

        String generated = seenInChain[0];
        assertThat(generated).as("32 位无横线十六进制").matches("[0-9a-f]{32}");
        assertThat(resp.getHeader(TraceIdFilter.HEADER)).isEqualTo(generated);
    }

    @Test
    @DisplayName("traceId 是空白串：当作没带，重新生成而不是把空白写进日志")
    void blankTraceIdFallsBackToGenerated() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/plans");
        req.addHeader(TraceIdFilter.HEADER, "   ");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        String[] seenInChain = new String[1];
        FilterChain chain = (request, response) -> seenInChain[0] = TraceIdFilter.current();

        traceIdFilter.doFilter(req, resp, chain);

        assertThat(seenInChain[0]).hasSize(32);
        assertThat(resp.getHeader(TraceIdFilter.HEADER)).isEqualTo(seenInChain[0]);
    }

    @Test
    @DisplayName("链路抛异常也要清理 MDC（finally 而不是顺序执行）")
    void clearsMdcWhenChainThrows() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/plans");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        FilterChain boom = (request, response) -> {
            throw new IllegalStateException("下游炸了");
        };

        try {
            traceIdFilter.doFilter(req, resp, boom);
        } catch (Exception ignored) {
            // 预期：异常原样往上抛
        }

        assertThat(TraceIdFilter.current()).isEmpty();
    }

    @Test
    @DisplayName("安全响应头四项一次给全，且不吞掉下游写的头")
    void setsFourSecurityHeaders() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/plans");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        FilterChain chain = (request, response) ->
            ((MockHttpServletResponse) response).setHeader("X-Biz", "kept");

        headersFilter.doFilter(req, resp, chain);

        assertThat(resp.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(resp.getHeader("X-Frame-Options")).isEqualTo("DENY");
        assertThat(resp.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(resp.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(resp.getHeader("X-Biz")).isEqualTo("kept");
    }
}
