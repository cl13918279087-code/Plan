package com.bank.cutplan.messaging.domain;

/**
 * 消息正文解码器（T-S4-03）。
 *
 * <p>与 {@link MessagePayloadEncoder} 对称：编码在写消息那侧，解码在消费那侧，
 * 两边都靠端口而不是各自直接依赖 Jackson（domain 不许碰框架）。
 */
public interface MessagePayloadDecoder {

    /**
     * 把 JSON 文本解成指定类型。
     *
     * @param payload JSON 文本
     * @param type    目标类型
     * @param <T>     目标类型
     * @return 解出来的对象
     */
    <T> T decode(String payload, Class<T> type);
}
