package com.bank.cutplan.task.domain.event;

import com.bank.cutplan.task.domain.model.TaskId;
import java.time.Instant;

/**
 * 领域事件的公共契约。刻意只暴露「何时、对谁」，不带任何框架注解：
 * 发布机制属于基础设施，domain 只负责声明「发生过什么」。
 */
public interface DomainEvent {

    /** 事件发生时刻（来自 ClockSupport，便于测试注入固定时钟）。 */
    Instant occurredAt();

    /** 事件主体：任务编号；计划级事件可用 planId 的字符串形式。 */
    TaskId subject();

    /** 事件类型名，用于日志与出箱消息的路由键。 */
    default String eventType() {
        return getClass().getSimpleName();
    }
}
