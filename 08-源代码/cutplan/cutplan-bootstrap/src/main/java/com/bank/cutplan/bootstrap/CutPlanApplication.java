package com.bank.cutplan.bootstrap;

import com.bank.cutplan.domain.shared.ClockSupport;
import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * 应用入口。
 *
 * <p>启动时把容器里的 {@link Clock} 装进 domain 的 {@link ClockSupport}，
 * 从此 business 代码取时间只有一个入口，测试可以注入固定时钟。
 */
@SpringBootApplication(scanBasePackages = "com.bank.cutplan")
public class CutPlanApplication {

    public static void main(String[] args) {
        SpringApplication.run(CutPlanApplication.class, args);
    }

    /** 全系统统一时钟。生产用系统时钟，测试用 fixed clock 覆盖。 */
    @Bean
    public Clock systemClock() {
        Clock clock = Clock.systemDefaultZone();
        ClockSupport.install(clock);
        return clock;
    }
}
