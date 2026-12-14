package com.bank.cutplan.messaging.domain;

/**
 * 消息正文编码器（T-S4-09）。
 *
 * <p>domain 不得依赖 Jackson（架构规则 L1），所以「把事件对象转成 JSON」这件事
 * 只能通过端口注入。放在 domain 而不是 application，是因为入队发生在业务用例里，
 * 用例层和基础设施层都可能需要编码。
 */
public interface MessagePayloadEncoder {

    /**
     * 把事件对象编码成 JSON 文本。
     *
     * @param event 事件对象
     * @return JSON 文本
     */
    String encode(Object event);
}
