package com.bank.cutplan.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

/**
 * 上下文加载守卫（T-S5-06 缺陷 D-01 的回归防护）。
 *
 * <p>为什么必须有这条：D-01 是「8 个 infrastructure 仓储既标 {@code @Repository}
 * 又被组合根 {@code @Bean} 显式装配」→ {@code BeanDefinitionOverrideException}，
 * <b>应用完全起不来</b>。而当时全仓只有纯单测，从不加载 Spring 上下文，
 * 所以这个缺陷一直活到压测前才被真启动打出来。纯单测永远发现不了装配层的问题。
 *
 * <p>刻意做得「轻」：不跑业务用例、不开 Web 容器、不连库（Flyway 关、连接池免探测）、
 * 把出箱扫描周期拉到 1 小时。目标是让它在 CI 里 2 秒内跑完——装配守卫一旦变重，
 * 就会被当成「慢测试」找理由跳过，等于没有。
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        // 装配问题与库无关，关掉 Flyway 就不必等迁移
        "spring.flyway.enabled=false",
        // 连接池不做启动探测：装配正确性不需要一条真连接
        "spring.datasource.hikari.initialization-fail-timeout=-1",
        // 出箱扫描默认 2s 一次，测试期间会空转打库；拉到 1 小时等于本次不跑
        "cutplan.outbox.scan-interval-ms=3600000"
    })
class ApplicationContextLoadTest {

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("全量装配能起来：没有 Bean 重复定义、没有缺依赖的构造参数")
    void contextLoads() {
        assertThat(context).isNotNull();
        // 抽查几个「装配链最长」的类型：它们要跨 组合根 → 基础设施 → 应用 → 领域 四层。
        // 按类型而非按名字断言：拦截器是 addInterceptors 里 new 的，不是 bean，
        // 名字断言会把「没这个 bean 名」误读成「装配坏了」。
        assertThat(context.getBean(com.bank.cutplan.task.domain.repository.TaskRepository.class))
            .isNotNull();
        assertThat(context.getBean(com.bank.cutplan.application.task.TaskQueryService.class)).isNotNull();
        assertThat(context.getBean(com.bank.cutplan.application.io.ImportService.class)).isNotNull();
        assertThat(context.getBean(com.bank.cutplan.application.io.ExportService.class)).isNotNull();
        assertThat(context.containsBean("systemClock")).isTrue();
    }
}
