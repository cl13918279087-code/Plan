package com.bank.cutplan.messaging.domain.model;

import java.time.Instant;

/**
 * 本地消息表里的一条待投递消息（T-S4-09，设计 §8.5）。
 *
 * <p>消息正文刻意用字符串而不是领域对象：出箱是「原样投递」的通道，
 * 投递方可能不在本进程内（外部系统回写、异步通知），中途任何一次序列化
 * 规则的调整都不该影响已经在表里的历史消息。
 *
 * @param id         主键，插入后回填
 * @param topic      主题，投递方按主题路由
 * @param payload    消息正文（JSON 文本）
 * @param retryCount 已重试次数，0 表示还没失败过
 * @param createdAt  入队时间
 */
public record OutboxMessage(Long id, String topic, String payload, int retryCount, Instant createdAt) {
}
