package com.bank.cutplan.adapter.web.common;

import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Web 层安全配置（T-S5-05）。
 *
 * <p>两件事：
 * <ul>
 *   <li>挂上计划级授权拦截器——授权写在拦截器里而不是每个控制器里，
 *       新增接口只要落在 {@code /api/v1/plans/**} 下就自动受控，
 *       不会因为「新同事忘了加一行判断」出现越权</li>
 *   <li>统一加安全响应头——等保三级测评里这几项是必查项，缺了要写整改</li>
 * </ul>
 */
@Configuration
public class WebSecurityConfig implements WebMvcConfigurer {

    private final PlanMemberRepository memberRepository;
    private final String mode;
    private final String userHeader;

    public WebSecurityConfig(
        PlanMemberRepository memberRepository,
        @Value("${cutplan.security.plan-access:enforce}") String mode,
        @Value("${cutplan.security.user-header:X-User-Id}") String userHeader) {
        this.memberRepository = memberRepository;
        this.mode = mode;
        this.userHeader = userHeader;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new PlanAccessInterceptor(memberRepository,
                PlanAccessInterceptor.Mode.parse(mode), userHeader))
            .addPathPatterns("/api/v1/plans/**");
    }

    /** 安全响应头。 */
    @Bean
    public FilterRegistrationBean<SecurityHeadersFilter> securityHeadersFilter() {
        FilterRegistrationBean<SecurityHeadersFilter> bean =
            new FilterRegistrationBean<>(new SecurityHeadersFilter());
        bean.addUrlPatterns("/*");
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return bean;
    }
}
