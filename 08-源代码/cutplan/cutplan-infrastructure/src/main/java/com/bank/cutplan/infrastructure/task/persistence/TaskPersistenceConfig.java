package com.bank.cutplan.infrastructure.task.persistence;

import com.bank.cutplan.task.domain.query.TaskQueryPort;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 任务持久化装配。
 *
 * <p>仓储实现自己不挂 {@code @Repository}：领域端口是接口，实现由这里显式 new 出来，
 * 装配关系一眼可见，也方便单测直接构造（不拉 Spring 容器）。
 */
@Configuration
@MapperScan("com.bank.cutplan.infrastructure.task.persistence")
public class TaskPersistenceConfig {

    @Bean
    public TaskRepository taskRepository(TaskMapper taskMapper) {
        return new MyBatisTaskRepository(taskMapper);
    }

    /** 列表页筛选/排序/分页端口（S-06，需求 4.17.1~4.17.3）。 */
    @Bean
    public TaskQueryPort taskQueryPort(TaskMapper taskMapper) {
        return new MyBatisTaskQueryPort(taskMapper);
    }
}
