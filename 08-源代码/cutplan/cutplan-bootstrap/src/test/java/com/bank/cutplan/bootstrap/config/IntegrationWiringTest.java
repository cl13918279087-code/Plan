package com.bank.cutplan.bootstrap.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.infrastructure.integration.http.HttpChangeTicketGateway;
import com.bank.cutplan.infrastructure.integration.mock.MockChangeTicketGateway;
import com.bank.cutplan.integration.domain.repository.ChangeTicketGateway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 接入模式切换守卫（T-S5-01）。
 *
 * <p>真正要防的不是「能不能切」，而是**切错了没人发现**：
 * 生产把 mode 写成 http 但地址为空时，若还静默回落到 Mock，
 * 变更单会被当成样例单排进计划，事故现场极难复盘。所以这里明确断言「启动失败」。
 */
class IntegrationWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of())
        .withUserConfiguration(IntegrationWiring.class,
            com.bank.cutplan.infrastructure.integration.mock.MockChangeTicketGateway.class,
            com.bank.cutplan.infrastructure.integration.mock.MockOrgDirectoryGateway.class,
            com.bank.cutplan.infrastructure.integration.mock.MockMessagePushGateway.class)
        .withPropertyValues("cutplan.integration.mode=mock");

    @Test
    @DisplayName("默认 mock 模式：装配本地适配器")
    void mockMode() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(ChangeTicketGateway.class);
            assertThat(context.getBean(ChangeTicketGateway.class))
                .isInstanceOf(MockChangeTicketGateway.class);
        });
    }

    @Test
    @DisplayName("http 模式且地址齐全：装配 HTTP 适配器")
    void httpMode() {
        runner.withPropertyValues(
                "cutplan.integration.mode=http",
                "cutplan.integration.ticket.base-url=http://127.0.0.1:18080",
                "cutplan.integration.org.base-url=http://127.0.0.1:18080",
                "cutplan.integration.push.base-url=http://127.0.0.1:18080")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(ChangeTicketGateway.class))
                    .isInstanceOf(HttpChangeTicketGateway.class);
            });
    }

    @Test
    @DisplayName("http 模式但地址缺失：启动即失败，不允许静默降级为 Mock")
    void httpModeWithoutBaseUrlFailsFast() {
        runner.withPropertyValues("cutplan.integration.mode=http")
            .run(context -> assertThat(context).hasFailed());
    }
}
