package com.bank.cutplan.infrastructure.mq;

import com.bank.cutplan.infrastructure.support.InfrastructureJson;
import com.bank.cutplan.messaging.domain.MessagePayloadDecoder;

/**
 * 基于 Jackson 的消息正文解码器（T-S4-03）。
 */
public class JacksonMessagePayloadDecoder implements MessagePayloadDecoder {

    @Override
    public <T> T decode(String payload, Class<T> type) {
        try {
            return InfrastructureJson.mapper().readValue(payload, type);
        } catch (Exception e) {
            throw new IllegalArgumentException("消息正文反序列化失败: " + type.getSimpleName(), e);
        }
    }
}
