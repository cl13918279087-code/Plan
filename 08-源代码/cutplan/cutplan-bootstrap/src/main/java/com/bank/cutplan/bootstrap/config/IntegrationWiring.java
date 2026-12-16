package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.integration.ExternalNotifyService;
import com.bank.cutplan.application.integration.ExternalTicketService;
import com.bank.cutplan.infrastructure.integration.http.HttpChangeTicketGateway;
import com.bank.cutplan.infrastructure.integration.http.HttpMessagePushGateway;
import com.bank.cutplan.infrastructure.integration.http.HttpOrgDirectoryGateway;
import com.bank.cutplan.integration.domain.repository.ChangeTicketGateway;
import com.bank.cutplan.integration.domain.repository.MessagePushGateway;
import com.bank.cutplan.integration.domain.repository.OrgDirectoryGateway;
import com.bank.cutplan.integration.domain.service.CircuitBreaker;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 组合根：外部系统接入（T-S5-01）。
 *
 * <p>两种接入模式由 {@code cutplan.integration.mode} 切换：
 * <ul>
 *   <li>{@code mock}（默认）：本地适配器，任何环境都能起，用于开发与演示；</li>
 *   <li>{@code http}：真实对端，地址/凭据缺失时启动即失败，不允许静默降级。</li>
 * </ul>
 * 用例层与端口一行不用改——这正是防腐层的意义。
 *
 * <p>熔断器全系统一个实例：它按 {@code ExternalSystem} 分维度记状态，
 * 每接一个系统新建一个实例反而会让"某个系统熔断了"这件事分散在多处。
 */
@Configuration
@EnableConfigurationProperties(IntegrationProperties.class)
public class IntegrationWiring {

    @Bean
    public CircuitBreaker circuitBreaker() {
        return new CircuitBreaker();
    }

    @Bean
    @ConditionalOnProperty(name = "cutplan.integration.mode", havingValue = "http")
    public ChangeTicketGateway httpChangeTicketGateway(IntegrationProperties properties) {
        return HttpChangeTicketGateway.create(
            properties.getTicket().getBaseUrl(), properties.getTicket().getToken(),
            properties.getConnectTimeoutMs(), properties.getRequestTimeoutMs());
    }

    @Bean
    @ConditionalOnProperty(name = "cutplan.integration.mode", havingValue = "http")
    public OrgDirectoryGateway httpOrgDirectoryGateway(IntegrationProperties properties) {
        return HttpOrgDirectoryGateway.create(
            properties.getOrg().getBaseUrl(), properties.getOrg().getToken(),
            properties.getConnectTimeoutMs(), properties.getRequestTimeoutMs());
    }

    @Bean
    @ConditionalOnProperty(name = "cutplan.integration.mode", havingValue = "http")
    public MessagePushGateway httpMessagePushGateway(IntegrationProperties properties) {
        return HttpMessagePushGateway.create(
            properties.getPush().getBaseUrl(), properties.getPush().getToken(),
            properties.getConnectTimeoutMs(), properties.getRequestTimeoutMs());
    }

    @Bean
    public ExternalTicketService externalTicketService(ChangeTicketGateway gateway,
                                                       CircuitBreaker breaker) {
        return new ExternalTicketService(gateway, breaker);
    }

    @Bean
    public ExternalNotifyService externalNotifyService(OrgDirectoryGateway orgGateway,
                                                       MessagePushGateway pushGateway,
                                                       CircuitBreaker breaker) {
        return new ExternalNotifyService(orgGateway, pushGateway, breaker);
    }
}
