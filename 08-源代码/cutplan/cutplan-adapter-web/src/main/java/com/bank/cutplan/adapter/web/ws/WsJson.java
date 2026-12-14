package com.bank.cutplan.adapter.web.ws;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;

/**
 * 事件序列化（内部小工具）。
 *
 * <p>不抛异常：事件推送失败不该影响业务事务——业务已经落库了，
 * 推不出去最多是别人晚半秒看到，把异常抛回调用方会让「保存成功但报错」。
 */
final class WsJson {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private WsJson() {
    }

    /** Map 转 JSON 文本；序列化失败时退化成只带类型的兜底报文。 */
    static String write(Map<String, Object> wire) {
        try {
            return MAPPER.writeValueAsString(wire);
        } catch (JsonProcessingException e) {
            Object type = wire.get("type");
            return "{\"type\":\"" + type + "\",\"payload\":{}}";
        }
    }
}
