package com.bank.cutplan.application.integration;

import com.bank.cutplan.integration.domain.model.ExternalSystem;
import com.bank.cutplan.integration.domain.model.Person;
import com.bank.cutplan.integration.domain.model.PushMessage;
import com.bank.cutplan.integration.domain.model.PushReceipt;
import com.bank.cutplan.integration.domain.repository.MessagePushGateway;
import com.bank.cutplan.integration.domain.repository.OrgDirectoryGateway;
import com.bank.cutplan.integration.domain.service.CircuitBreaker;
import com.bank.cutplan.integration.domain.service.ExternalCallGuard;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 人员与推送接入用例（T-S5-01）。
 *
 * <p>降级策略写在用例层而不是适配器：人员查不到时返回空 Optional 让调用方用"工号"兜底展示，
 * 而不是抛异常把整页导出打断；推送失败则必须抛出来，因为漏发通知是业务事故。
 */
public class ExternalNotifyService {

    private final OrgDirectoryGateway orgGateway;
    private final MessagePushGateway pushGateway;
    private final ExternalCallGuard orgGuard;
    private final ExternalCallGuard pushGuard;

    public ExternalNotifyService(OrgDirectoryGateway orgGateway, MessagePushGateway pushGateway,
                                 CircuitBreaker breaker) {
        this.orgGateway = Objects.requireNonNull(orgGateway, "orgGateway");
        this.pushGateway = Objects.requireNonNull(pushGateway, "pushGateway");
        Objects.requireNonNull(breaker, "breaker");
        this.orgGuard = new ExternalCallGuard(breaker);
        this.pushGuard = new ExternalCallGuard(breaker);
    }

    /** 工号翻姓名；查不到（或组织系统不可用）时给空，调用方回退展示工号。 */
    public Optional<Person> findPerson(String employeeNo) {
        try {
            return orgGuard.execute(ExternalSystem.ORG_DIRECTORY,
                () -> orgGateway.findByEmployeeNo(employeeNo));
        } catch (BusinessException e) {
            return Optional.empty();
        }
    }

    /** 批量翻姓名；对端不可用时整批降级为空表。 */
    public Map<String, Person> findPersons(List<String> employeeNos) {
        return employeeNos.stream().distinct()
            .map(no -> Map.entry(no, findPerson(no)))
            .filter(entry -> entry.getValue().isPresent())
            .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,
                entry -> entry.getValue().orElseThrow()));
    }

    /** 推送消息；失败必须上抛（漏发通知是事故，不能吞）。 */
    public PushReceipt push(PushMessage message) {
        return pushGuard.execute(ExternalSystem.MESSAGE_PUSH, () -> {
            PushReceipt receipt = pushGateway.send(message);
            if (receipt == null || !receipt.accepted()) {
                throw new BusinessException(ErrorCode.E10006,
                    "消息推送未受理：" + (receipt == null ? "无回执" : receipt.reason()));
            }
            return receipt;
        });
    }
}