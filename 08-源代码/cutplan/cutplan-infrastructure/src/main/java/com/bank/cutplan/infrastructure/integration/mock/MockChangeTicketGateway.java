package com.bank.cutplan.infrastructure.integration.mock;

import com.bank.cutplan.integration.domain.model.ChangeTicket;
import com.bank.cutplan.integration.domain.model.TicketStatus;
import com.bank.cutplan.integration.domain.model.TicketWriteBack;
import com.bank.cutplan.integration.domain.repository.ChangeTicketGateway;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 变更单网关的本地 Mock（T-S5-01）。
 *
 * <p>用途：对端地址/凭据没到位时让整条链路（校验、排期、回写、熔断）都能跑通，
 * 联调时只换配置不换代码。内置三张样例单覆盖"可排期 / 已驳回 / 不存在"。
 *
 * <p>故意把数据放在内存而不是常量表：契约测试要能把"回写"结果读回来验幂等，
 * 常量表做不到这件事。
 */
@Component
@ConditionalOnProperty(name = "cutplan.integration.mode", havingValue = "mock",
    matchIfMissing = true)
public class MockChangeTicketGateway implements ChangeTicketGateway {

    private final Map<String, ChangeTicket> tickets = new ConcurrentHashMap<>();
    private final Map<String, TicketWriteBack> writeBacks = new ConcurrentHashMap<>();

    /** 构造时灌入样例数据。 */
    public MockChangeTicketGateway() {
        LocalDateTime start = LocalDateTime.of(2026, 12, 20, 22, 0);
        tickets.put("CHG-20261220-001", new ChangeTicket("CHG-20261220-001", "核心系统版本升级",
            TicketStatus.APPROVED, start, start.plusHours(4), "10001", "D-IT-01"));
        tickets.put("CHG-20261220-002", new ChangeTicket("CHG-20261220-002", "日终批处理扩容",
            TicketStatus.REJECTED, start.plusDays(1), start.plusDays(1).plusHours(2), "10002",
            "D-IT-02"));
    }

    @Override
    public Optional<ChangeTicket> fetch(String ticketNo) {
        return Optional.ofNullable(tickets.get(ticketNo));
    }

    @Override
    public void writeBack(TicketWriteBack writeBack) {
        // 以幂等键为键存：同一结论重试只会覆盖自己，等价于对端幂等
        writeBacks.put(writeBack.idempotencyKey(), writeBack);
    }

    /** 测试用：已回写记录数。 */
    public int writeBackCount() {
        return writeBacks.size();
    }
}