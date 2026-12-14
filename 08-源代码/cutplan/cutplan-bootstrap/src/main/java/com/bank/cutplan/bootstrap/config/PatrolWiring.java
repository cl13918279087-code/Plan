package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.patrol.PatrolService;
import com.bank.cutplan.application.patrol.PatrolSettings;
import com.bank.cutplan.infrastructure.patrol.persistence.MyBatisPatrolRepository;
import com.bank.cutplan.infrastructure.patrol.persistence.PatrolMapper;
import com.bank.cutplan.messaging.domain.repository.MessageTable;
import com.bank.cutplan.patrol.domain.repository.PatrolRepository;
import com.bank.cutplan.patrol.domain.service.WbsConsistencyChecker;
import com.bank.cutplan.task.domain.repository.TaskIdSequenceRepository;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 组合根：日巡检装配（T-S4-08）。
 *
 * <p>阈值走配置：六位编号的告警线本质是「位宽决定的」，换编号方案时改配置即可，
 * 不该让运维改代码重发版。
 */
@Configuration
@MapperScan("com.bank.cutplan.infrastructure.patrol.persistence")
public class PatrolWiring {

    @Bean
    public PatrolRepository patrolRepository(PatrolMapper mapper) {
        return new MyBatisPatrolRepository(mapper);
    }

    @Bean
    public PatrolService patrolService(
        PatrolRepository patrolRepository, MessageTable messageTable,
        TaskIdSequenceRepository sequenceRepository,
        @Value("${cutplan.patrol.outbox-backlog-limit:1000}") long outboxBacklogLimit,
        @Value("${cutplan.patrol.sequence-warn-value:900000}") long sequenceWarnValue) {
        return new PatrolService(patrolRepository, messageTable, sequenceRepository,
            new WbsConsistencyChecker(),
            new PatrolSettings(outboxBacklogLimit, sequenceWarnValue));
    }
}