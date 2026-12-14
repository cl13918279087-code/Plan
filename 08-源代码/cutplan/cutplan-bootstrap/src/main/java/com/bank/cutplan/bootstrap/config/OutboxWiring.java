package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.messaging.LoggingMessageAlert;
import com.bank.cutplan.infrastructure.mq.JacksonMessagePayloadEncoder;
import com.bank.cutplan.infrastructure.mq.MyBatisMessageTable;
import com.bank.cutplan.infrastructure.mq.OutboxMapper;
import com.bank.cutplan.application.messaging.OutboxDispatcher;
import com.bank.cutplan.messaging.domain.MessageAlert;
import com.bank.cutplan.messaging.domain.MessageHandler;
import com.bank.cutplan.messaging.domain.MessagePayloadEncoder;
import com.bank.cutplan.messaging.domain.repository.MessageTable;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 组合根：本地消息表与出箱（T-S4-09，设计 §8.5）。
 *
 * <p>调度开关放在这里而不是 {@code CutPlanApplication}：
 * 出箱是唯一用到定时调度的能力，单独成类可以一眼看出「本进程会自己跑定时任务」，
 * 也方便将来把出箱拆成独立部署单元时按需关掉。
 */
@Configuration
@EnableScheduling
@MapperScan("com.bank.cutplan.infrastructure.mq")
public class OutboxWiring {

    @Bean
    public MessageTable messageTable(OutboxMapper mapper) {
        return new MyBatisMessageTable(mapper);
    }

    @Bean
    public MessagePayloadEncoder messagePayloadEncoder(ObjectMapper mapper) {
        return new JacksonMessagePayloadEncoder(mapper);
    }

    @Bean
    public MessageAlert messageAlert() {
        return new LoggingMessageAlert();
    }

    /**
     * 出箱投递器。
     *
     * <p>处理器按类型注入：Spring 会把容器里所有 {@link MessageHandler} 收进来，
     * 出箱自己按主题建索引，重复主题在构造时就报错（配置错误要尽早暴露）。
     */
    @Bean
    public OutboxDispatcher outboxDispatcher(MessageTable messageTable,
                                             List<MessageHandler> handlers,
                                             MessageAlert alert,
                                             @Value("${cutplan.outbox.max-retry:10}") int maxRetry) {
        return new OutboxDispatcher(messageTable, handlers, maxRetry, alert);
    }
}
