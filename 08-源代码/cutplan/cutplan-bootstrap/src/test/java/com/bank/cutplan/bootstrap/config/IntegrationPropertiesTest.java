package com.bank.cutplan.bootstrap.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 外部系统接入配置的默认值守卫（切片 57）。
 *
 * <p>为什么值得钉：{@code mode} 默认必须是 {@code mock} —— 若默认值被改成 {@code http}
 * 而配置漏写，启动会因缺 baseUrl 直接失败（这是设计要的）；反过来若 {@code mode}
 * 默认值被写成空串，模式判断会落到 else 分支，生产上会拿 Mock 把变更单当样例单排进计划，
 * 全程无报错。所以「默认 mock」「三个 Endpoint 各自独立、不为 null」是必须钉住的契约。
 */
class IntegrationPropertiesTest {

    @Test
    @DisplayName("默认配置：mode=mock，两个超时有值，三个接入点各自独立非 null")
    void defaultsAreSafe() {
        IntegrationProperties props = new IntegrationProperties();

        assertThat(props.getMode()).isEqualTo("mock");
        assertThat(props.getConnectTimeoutMs()).isPositive();
        assertThat(props.getRequestTimeoutMs())
            .isPositive()
            .isGreaterThanOrEqualTo(props.getConnectTimeoutMs());

        assertThat(props.getTicket()).isNotNull();
        assertThat(props.getOrg()).isNotNull();
        assertThat(props.getPush()).isNotNull();
        // 三个接入点绝不能共用同一个实例：改工单地址不该把组织接口也改掉
        assertThat(props.getTicket()).isNotSameAs(props.getOrg());
        assertThat(props.getOrg()).isNotSameAs(props.getPush());
    }

    @Test
    @DisplayName("setter 生效：切换 http 模式与超时能被读回（绑定器写的就是这些 setter）")
    void settersAreWired() {
        IntegrationProperties props = new IntegrationProperties();
        props.setMode("http");
        props.setConnectTimeoutMs(1500);
        props.setRequestTimeoutMs(9000);
        props.getTicket().setBaseUrl("https://chg.internal.example/api");
        props.getTicket().setToken("t-1");

        assertThat(props.getMode()).isEqualTo("http");
        assertThat(props.getConnectTimeoutMs()).isEqualTo(1500);
        assertThat(props.getRequestTimeoutMs()).isEqualTo(9000);
        assertThat(props.getTicket().getBaseUrl()).isEqualTo("https://chg.internal.example/api");
        assertThat(props.getTicket().getToken()).isEqualTo("t-1");
        // 只配了工单接口，组织接口必须仍是空，避免串用凭据
        assertThat(props.getOrg().getBaseUrl()).isNull();
        assertThat(props.getOrg().getToken()).isNull();
    }
}