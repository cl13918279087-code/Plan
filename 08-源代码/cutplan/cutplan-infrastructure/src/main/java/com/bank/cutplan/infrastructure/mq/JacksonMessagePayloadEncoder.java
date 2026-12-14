package com.bank.cutplan.infrastructure.mq;

import com.bank.cutplan.messaging.domain.MessagePayloadEncoder;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 基于 Jackson 的消息正文编码器（T-S4-09）。
 */
public class JacksonMessagePayloadEncoder implements MessagePayloadEncoder {

    private final ObjectMapper mapper;

    public JacksonMessagePayloadEncoder(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public String encode(Object event) {
        if (event == null) {
            return "null";
        }
        try {
            return mapper.writeValueAsString(event);
        } catch (JsonProcessingException ex) {
            // 编码失败说明事件对象本身有问题（循环引用、无法序列化的字段），
            // 这类失败重试多少次都没用，直接让调用方在建消息时就知道
            throw new IllegalArgumentException(
                "消息正文序列化失败: " + event.getClass().getName(), ex);
        }
    }
}
