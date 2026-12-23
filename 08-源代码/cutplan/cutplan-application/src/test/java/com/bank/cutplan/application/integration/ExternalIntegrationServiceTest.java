package com.bank.cutplan.application.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bank.cutplan.integration.domain.model.ChangeTicket;
import com.bank.cutplan.integration.domain.model.ExternalSystem;
import com.bank.cutplan.integration.domain.model.Person;
import com.bank.cutplan.integration.domain.model.PushMessage;
import com.bank.cutplan.integration.domain.model.PushReceipt;
import com.bank.cutplan.integration.domain.model.TicketStatus;
import com.bank.cutplan.integration.domain.model.TicketWriteBack;
import com.bank.cutplan.integration.domain.repository.ChangeTicketGateway;
import com.bank.cutplan.integration.domain.repository.MessagePushGateway;
import com.bank.cutplan.integration.domain.repository.OrgDirectoryGateway;
import com.bank.cutplan.integration.domain.service.CircuitBreaker;
import com.bank.cutplan.shared.BusinessException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 外部接入用例测试（T-S5-01）。
 *
 * <p>重点在"降级边界"：查人失败要降级为空（不影响导出），推送失败要上抛（漏发是事故），
 * 变更单状态不允许排期要给出可读原因。
 */
class ExternalIntegrationServiceTest {

    private FakeTicketGateway ticketGateway;
    private FakeOrgGateway orgGateway;
    private FakePushGateway pushGateway;
    private ExternalTicketService ticketService;
    private ExternalNotifyService notifyService;

    @BeforeEach
    void setUp() {
        CircuitBreaker breaker = new CircuitBreaker();
        ticketGateway = new FakeTicketGateway();
        orgGateway = new FakeOrgGateway();
        pushGateway = new FakePushGateway();
        ticketService = new ExternalTicketService(ticketGateway, breaker);
        notifyService = new ExternalNotifyService(orgGateway, pushGateway, breaker);
    }

    @Test
    @DisplayName("可排期变更单正常返回")
    void returnsSchedulableTicket() {
        ChangeTicket ticket = ticketService.requireSchedulable("CHG-1");
        assertEquals(TicketStatus.APPROVED, ticket.status());
    }

    @Test
    @DisplayName("已驳回的变更单不允许排期，错误信息带状态")
    void rejectsNonSchedulableTicket() {
        BusinessException ex = assertThrows(BusinessException.class,
            () -> ticketService.requireSchedulable("CHG-REJECTED"));

        assertEquals("E10001", ex.code().name());
        assertTrue(String.valueOf(ex.args()[0]).contains("REJECTED"));
    }

    @Test
    @DisplayName("回写带上幂等键，重复回写对端只记一条")
    void writeBackCarriesIdempotencyKey() {
        LocalDateTime start = LocalDateTime.of(2026, 12, 20, 22, 0);

        ticketService.writeBack("CHG-1", start, start.plusHours(2), "完成", "CHG-1:DONE");
        ticketService.writeBack("CHG-1", start, start.plusHours(2), "完成", "CHG-1:DONE");

        assertEquals(1, ticketGateway.writeBacks.size());
        assertEquals("CHG-1:DONE", ticketGateway.writeBacks.get(0).idempotencyKey());
    }

    @Test
    @DisplayName("组织系统不可用时查人降级为空，不抛异常")
    void personLookupDegradesGracefully() {
        orgGateway.fail = true;

        assertTrue(notifyService.findPerson("10001").isEmpty());
    }

    @Test
    @DisplayName("推送受理后返回回执，messageId 要透传给调用方（异步通道靠它查投递）")
    void acceptedPushReturnsReceiptWithMessageId() {
        PushReceipt receipt = notifyService.push(new PushMessage(PushMessage.Channel.IM,
            List.of("10001"), "PLAN_REMIND", Map.of("plan", "P-1"), "K-0"));

        assertTrue(receipt.accepted());
        assertEquals("M-1", receipt.messageId());
    }

    @Test
    @DisplayName("推送未受理要上抛，不能静默丢消息")
    void pushFailurePropagates() {
        pushGateway.accept = false;

        BusinessException ex = assertThrows(BusinessException.class,
            () -> notifyService.push(new PushMessage(PushMessage.Channel.IM, List.of("10001"),
                "PLAN_REMIND", Map.of(), "K-1")));

        assertEquals("E10006", ex.code().name());
    }

    @Test
    @DisplayName("对端返回无回执：抛 E10006 并说明「无回执」，不能变成 NPE 让上层看不懂")
    void pushWithoutReceiptIsRejectedNotNpe() {
        pushGateway.returnNull = true;

        BusinessException ex = assertThrows(BusinessException.class,
            () -> notifyService.push(new PushMessage(PushMessage.Channel.SMS, List.of("10001"),
                "PLAN_REMIND", Map.of(), "K-2")));

        assertEquals("E10006", ex.code().name());
        assertTrue(String.valueOf(ex.args()[0]).contains("无回执"));
    }

    @Test
    @DisplayName("未受理时错误文案带上对端给出的原因，便于值班定位")
    void rejectedPushCarriesPeerReason() {
        pushGateway.accept = false;

        BusinessException ex = assertThrows(BusinessException.class,
            () -> notifyService.push(new PushMessage(PushMessage.Channel.EMAIL, List.of("10001"),
                "PLAN_REMIND", Map.of(), "K-3")));

        assertTrue(String.valueOf(ex.args()[0]).contains("通道维护"));
    }

    @Test
    @DisplayName("批量翻姓名：重复工号只查一次，查不到的人被丢掉（调用方回退展示工号）")
    void batchLookupDeduplicatesAndSkipsUnknown() {
        Map<String, Person> persons = notifyService.findPersons(List.of("10001", "10001", "99999"));

        assertEquals(1, persons.size());
        assertEquals("张三", persons.get("10001").name());
        assertFalse(persons.containsKey("99999"));
    }

    @Test
    @DisplayName("批量翻姓名：对端不可用时整批降级为空表，不打断导出")
    void batchLookupDegradesToEmptyWhenDirectoryDown() {
        orgGateway.fail = true;

        assertTrue(notifyService.findPersons(List.of("10001", "10002")).isEmpty());
    }

    /** 假变更单网关。 */
    private static final class FakeTicketGateway implements ChangeTicketGateway {

        private final List<TicketWriteBack> writeBacks = new ArrayList<>();

        @Override
        public Optional<ChangeTicket> fetch(String ticketNo) {
            if ("CHG-REJECTED".equals(ticketNo)) {
                return Optional.of(new ChangeTicket(ticketNo, "被驳回的单", TicketStatus.REJECTED,
                    null, null, "10001", "D-IT-01"));
            }
            return Optional.of(new ChangeTicket(ticketNo, "升级", TicketStatus.APPROVED,
                LocalDateTime.of(2026, 12, 20, 22, 0), LocalDateTime.of(2026, 12, 21, 2, 0),
                "10001", "D-IT-01"));
        }

        @Override
        public void writeBack(TicketWriteBack writeBack) {
            // 对端承诺幂等：同键只留一条，假实现也要守住这个契约，否则测不出真问题
            writeBacks.removeIf(existing -> existing.idempotencyKey()
                .equals(writeBack.idempotencyKey()));
            writeBacks.add(writeBack);
        }
    }

    /** 假组织网关。 */
    private static final class FakeOrgGateway implements OrgDirectoryGateway {

        private boolean fail;

        @Override
        public Optional<Person> findByEmployeeNo(String employeeNo) {
            if (fail) {
                throw new IllegalStateException("组织系统不可用");
            }
            if ("99999".equals(employeeNo)) {
                // 对端查不到这个人：这是正常返回，不是故障，必须区别于「不可用」
                return Optional.empty();
            }
            return Optional.of(new Person(employeeNo, "张三", "D-IT-01", "一部", true));
        }

        @Override
        public List<Person> listByDept(String deptCode) {
            return List.of();
        }
    }

    /** 假推送网关。 */
    private static final class FakePushGateway implements MessagePushGateway {

        private boolean accept = true;
        private boolean returnNull;

        @Override
        public PushReceipt send(PushMessage message) {
            if (returnNull) {
                return null;
            }
            return accept ? PushReceipt.accepted("M-1") : PushReceipt.rejected("通道维护");
        }
    }
}