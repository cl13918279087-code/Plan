package com.bank.cutplan.application.messaging;

import com.bank.cutplan.messaging.domain.MessageAlert;
import com.bank.cutplan.messaging.domain.model.OutboxMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 默认告警实现：写 ERROR 日志（T-S4-09）。
 *
 * <p>接真实告警渠道（短信/企微/电话）时另加实现即可，出箱逻辑不用动。
 */
public class LoggingMessageAlert implements MessageAlert {

    private static final Logger log = LoggerFactory.getLogger(LoggingMessageAlert.class);

    @Override
    public void failed(OutboxMessage message, String reason) {
        log.error("出箱消息重试超限，已转失败终态: id={} topic={} retry={} reason={}",
            message.id(), message.topic(), message.retryCount(), reason);
    }
}
