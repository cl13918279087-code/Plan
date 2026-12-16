package com.bank.cutplan.bootstrap.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 外部系统接入配置（T-S5-01）。
 *
 * <p>{@code mode=mock} 时不看地址与凭据，任何环境都能起；
 * {@code mode=http} 时缺地址立即启动失败——宁可起不来，也不要在生产静默用 Mock
 * 把变更单当"样例单"排进计划。
 */
@ConfigurationProperties(prefix = "cutplan.integration")
public class IntegrationProperties {

    /** 接入模式：mock（本地适配器）/ http（真实对端）。默认 mock。 */
    private String mode = "mock";

    /** 连接超时（毫秒）。 */
    private int connectTimeoutMs = 2000;

    /** 单次请求读超时（毫秒）。 */
    private int requestTimeoutMs = 5000;

    private final Endpoint ticket = new Endpoint();

    private final Endpoint org = new Endpoint();

    private final Endpoint push = new Endpoint();

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    public int getConnectTimeoutMs() {
        return connectTimeoutMs;
    }

    public void setConnectTimeoutMs(int connectTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
    }

    public int getRequestTimeoutMs() {
        return requestTimeoutMs;
    }

    public void setRequestTimeoutMs(int requestTimeoutMs) {
        this.requestTimeoutMs = requestTimeoutMs;
    }

    public Endpoint getTicket() {
        return ticket;
    }

    public Endpoint getOrg() {
        return org;
    }

    public Endpoint getPush() {
        return push;
    }

    /** 单个外部系统的接入点。 */
    public static class Endpoint {

        /** 基地址，例如 https://chg.internal.example/api。 */
        private String baseUrl;

        /** 访问令牌（Bearer）；由环境变量注入，不写进仓库。 */
        private String token;

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getToken() {
            return token;
        }

        public void setToken(String token) {
            this.token = token;
        }
    }
}