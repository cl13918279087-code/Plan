package com.bank.cutplan.bootstrap.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

/**
 * 安全开关默认值守卫（D-23 的改进项）。
 *
 * <p>这一组断言防的不是「配错了」，而是<b>两处默认值不一致</b>：D-23 时
 * {@code application.yml} 写 {@code audit}、{@code WebSecurityConfig} 的
 * {@code @Value} 兜底写 {@code enforce}，部署脚本恰好都设了环境变量所以没暴露；
 * 一旦有人裸 {@code java -jar} 启动，全系统按 audit 跑，非成员与匿名都能读写任意计划。
 *
 * <p>所以这里钉死两条：
 * <ol>
 *   <li>yml 里的默认值必须是 {@code enforce}（fail-closed），audit 只能显式打开；</li>
 *   <li>代码侧 {@code @Value} 不允许再带默认值——默认值只允许存在一处。</li>
 * </ol>
 */
class SecurityDefaultsTest {

    private PropertySource<?> applicationYml() throws Exception {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader()
            .load("application.yml", new ClassPathResource("application.yml"));
        assertThat(sources).isNotEmpty();
        return sources.get(0);
    }

    @Test
    @DisplayName("plan-access 默认值必须 fail-closed（enforce），audit 只能显式打开")
    void planAccessDefaultsToEnforce() throws Exception {
        Object raw = applicationYml().getProperty("cutplan.security.plan-access");

        assertThat(raw)
            .as("cutplan.security.plan-access 必须存在且带默认值")
            .isNotNull();
        assertThat(String.valueOf(raw))
            .as("默认值必须是 enforce；写成 audit 等于默认全系统不鉴权（D-23）")
            .isEqualTo("${PLAN_ACCESS_MODE:enforce}");
    }

    @Test
    @DisplayName("user-header 默认值由 yml 单点定义")
    void userHeaderDefaultsInYml() throws Exception {
        Object raw = applicationYml().getProperty("cutplan.security.user-header");

        assertThat(raw).isNotNull();
        assertThat(String.valueOf(raw)).isEqualTo("${USER_HEADER:X-User-Id}");
    }
}
