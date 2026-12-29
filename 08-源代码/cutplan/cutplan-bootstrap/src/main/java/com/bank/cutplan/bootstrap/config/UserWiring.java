package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.user.UserNameService;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.user.domain.repository.UserRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 组合根：用户姓名装配（切片 S-39）。
 *
 * <p>仓储实现 {@code MyBatisUserRepository} 自己挂 {@code @Component}，这里只注册用例，
 * 避免同一类型出现两个候选（S-18c 踩过）。
 */
@Configuration
public class UserWiring {

    @Bean
    public UserNameService userNameService(UserRepository repository, AuditLogRepository auditLog) {
        return new UserNameService(repository, auditLog);
    }
}
