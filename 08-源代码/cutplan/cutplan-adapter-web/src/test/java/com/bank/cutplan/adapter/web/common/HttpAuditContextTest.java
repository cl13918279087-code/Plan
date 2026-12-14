package com.bank.cutplan.adapter.web.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 审计上下文取值（T-S4-07）。
 *
 * <p>盯住 IP 的清洗：{@code audit_log.operator_ip} 是 inet 列，
 * 一个带端口或带主机名的字符串就能让审计写不进去，把业务事务一起拖垮。
 */
class HttpAuditContextTest {

    private final HttpAuditContext context = new HttpAuditContext();

    @BeforeEach
    void setUp() {
        MDC.clear();
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @DisplayName("优先取 X-Forwarded-For 的第一段")
    void takesFirstForwardedSegment() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Forwarded-For", "203.0.113.7, 10.0.0.1, 10.0.0.2");
        request.setRemoteAddr("10.0.0.1");
        bind(request);

        assertThat(context.operatorIp()).isEqualTo("203.0.113.7");
    }

    @Test
    @DisplayName("没有转发头时回退到 remoteAddr")
    void fallsBackToRemoteAddr() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("192.0.2.10");
        bind(request);

        assertThat(context.operatorIp()).isEqualTo("192.0.2.10");
    }

    @Test
    @DisplayName("非法地址返回 null，不透传给 inet 列")
    void illegalAddressBecomesNull() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Forwarded-For", "unknown.example.com");
        request.setRemoteAddr("not-an-ip");
        bind(request);

        assertThat(context.operatorIp()).isNull();
    }

    @Test
    @DisplayName("带端口的地址不当作 IP（inet 列不接受端口）")
    void addressWithPortRejected() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Forwarded-For", "203.0.113.7:54321");
        request.setRemoteAddr("10.0.0.1");
        bind(request);

        assertThat(context.operatorIp()).isEqualTo("10.0.0.1");
    }

    @Test
    @DisplayName("不在请求上下文中（定时任务）时返回 null")
    void noRequestContext() {
        assertThat(context.operatorIp()).isNull();
        assertThat(context.traceId()).isNull();
    }

    @Test
    @DisplayName("traceId 从 MDC 取")
    void traceIdFromMdc() {
        MDC.put(TraceIdFilter.MDC_KEY, "trace-123");

        assertThat(context.traceId()).isEqualTo("trace-123");
    }

    private static void bind(MockHttpServletRequest request) {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }
}
