package com.bank.cutplan.infrastructure.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bank.cutplan.infrastructure.integration.mock.MockChangeTicketGateway;
import com.bank.cutplan.infrastructure.integration.mock.MockMessagePushGateway;
import com.bank.cutplan.infrastructure.integration.mock.MockOrgDirectoryGateway;
import com.bank.cutplan.integration.domain.model.ChangeTicket;
import com.bank.cutplan.integration.domain.model.PushMessage;
import com.bank.cutplan.integration.domain.model.PushReceipt;
import com.bank.cutplan.integration.domain.model.TicketStatus;
import com.bank.cutplan.integration.domain.model.TicketWriteBack;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 防腐层适配器契约测试（T-S5-01）。
 *
 * <p>这些断言就是"对端必须满足的承诺"，HTTP 适配器接真地址后应原样复用：
 * 幂等键去重、离职人员仍可查、状态映射不变。Mock 只是第一个实现者。
 */
class IntegrationGatewayContractTest {

    @Test
    @DisplayName("变更单：可取到样例单，未知名给空")
    void changeTicketFetch() {
        MockChangeTicketGateway gateway = new MockChangeTicketGateway();

        ChangeTicket ticket = gateway.fetch("CHG-20261220-001").orElseThrow();

        assertEquals(TicketStatus.APPROVED, ticket.status());
        assertTrue(ticket.schedulable());
        assertTrue(gateway.fetch("CHG-NOT-EXIST").isEmpty());
    }

    @Test
    @DisplayName("变更单：同幂等键回写两次只留一条")
    void changeTicketWriteBackIsIdempotent() {
        MockChangeTicketGateway gateway = new MockChangeTicketGateway();
        LocalDateTime start = LocalDateTime.of(2026, 12, 20, 22, 0);
        TicketWriteBack writeBack = new TicketWriteBack("CHG-20261220-001", TicketStatus.COMPLETED,
            start, start.plusHours(3), "实施完成", "CHG-20261220-001:COMPLETED");

        gateway.writeBack(writeBack);
        gateway.writeBack(writeBack);

        assertEquals(1, gateway.writeBackCount());
    }

    @Test
    @DisplayName("组织人员：离职人员仍可查到，部门列表只含该部门")
    void orgDirectory() {
        MockOrgDirectoryGateway gateway = new MockOrgDirectoryGateway();

        assertFalse(gateway.findByEmployeeNo("10003").orElseThrow().active());
        assertEquals(2, gateway.listByDept("D-IT-01").size());
        assertTrue(gateway.findByEmployeeNo("99999").isEmpty());
    }

    @Test
    @DisplayName("消息推送：同幂等键重试不重复发")
    void pushIsIdempotent() {
        MockMessagePushGateway gateway = new MockMessagePushGateway();
        PushMessage message = new PushMessage(PushMessage.Channel.IM, List.of("10001"),
            "PLAN_REMIND", Map.of("planName", "12月投产"), "PLAN-1:REMIND:20261214");

        PushReceipt first = gateway.send(message);
        PushReceipt second = gateway.send(message);

        assertTrue(first.accepted());
        assertEquals(first.messageId(), second.messageId());
        assertEquals(1, gateway.sentCount());
    }
}