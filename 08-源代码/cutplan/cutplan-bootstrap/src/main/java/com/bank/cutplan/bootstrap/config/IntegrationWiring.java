package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.integration.ExternalNotifyService;
import com.bank.cutplan.application.integration.ExternalTicketService;
import com.bank.cutplan.integration.domain.model.ExternalSystem;
import com.bank.cutplan.integration.domain.repository.ChangeTicketGateway;
import com.bank.cutplan.integration.domain.repository.MessagePushGateway;
import com.bank.cutplan.integration.domain.repository.OrgDirectoryGateway;
import com.bank.cutplan.integration.domain.service.CircuitBreaker;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 组合根：外部系统接入（T-S5-01）。
 *
 * <p>当前装配的是本地 Mock 适配器（{@code infrastructure.integration.mock}）。
 * 对端地址与凭据到位后，新增 HTTP 适配器并在此按 {@code cutplan.integration.mode}
 * 切换（{@code mock} / {@code http}），用例层与端口一行不用改——这正是防腐层的意义。
 *
 * <p>熔断器全系统一个实例：它按 {@link ExternalSystem} 分维度记状态，
 * 每接一个系统新建一个实例反而会让"某个系统熔断了"这件事分散在多处。
 */
@Configuration
public class IntegrationWiring {

    @Bean
    public CircuitBreaker circuitBreaker() {
        return new CircuitBreaker();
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