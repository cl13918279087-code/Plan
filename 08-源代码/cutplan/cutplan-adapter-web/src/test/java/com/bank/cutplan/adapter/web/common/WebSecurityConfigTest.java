package com.bank.cutplan.adapter.web.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bank.cutplan.io.domain.repository.ExportJobRepository;
import com.bank.cutplan.io.domain.repository.ImportJobRepository;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.InterceptorRegistration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;

/**
 * 安全配置是「漏一处就等于没做」的东西：拦截器少挂一条路径，那类接口就对陌生人开放。
 *
 * <p>这里断言的是**注册范围**（{@code /api/v1/**} 全量）与安全头的注册方式，
 * 而不是拦截器内部逻辑（那部分在 {@link PlanAccessInterceptorTest}）。
 */
@DisplayName("WebSecurityConfig")
class WebSecurityConfigTest {

    private static WebSecurityConfig config(String mode) {
        return new WebSecurityConfig(
            mock(PlanMemberRepository.class), mock(PlanRepository.class),
            mock(TaskRepository.class), mock(ExportJobRepository.class),
            mock(ImportJobRepository.class), mode, "X-User-Id");
    }

    @Test
    @DisplayName("拦截器挂在整个 /api/v1/** 上，不是只挂 /plans/**")
    void registersInterceptorOnAllApiPaths() {
        InterceptorRegistry registry = mock(InterceptorRegistry.class);
        InterceptorRegistration registration = mock(InterceptorRegistration.class);
        when(registry.addInterceptor(any())).thenReturn(registration);
        when(registration.addPathPatterns(any(String[].class))).thenReturn(registration);

        config("audit").addInterceptors(registry);

        verify(registration).addPathPatterns("/api/v1/**");
    }

    @Test
    @DisplayName("安全头过滤器：/* 全路径、排在最高优先级之后（要在业务过滤器之前）")
    void registersSecurityHeadersFilter() {
        FilterRegistrationBean<SecurityHeadersFilter> bean = config("audit").securityHeadersFilter();

        assertThat(bean.getFilter()).isInstanceOf(SecurityHeadersFilter.class);
        assertThat(bean.getUrlPatterns()).containsExactly("/*");
        assertThat(bean.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 10);
    }

    @Test
    @DisplayName("三种模式都能构造：模式串由 PlanAccessInterceptor.Mode.parse 校验，非法值启动即失败")
    void acceptsDeclaredModes() {
        for (String mode : new String[] {"audit", "enforce", "off"}) {
            assertThat(config(mode)).as("模式 %s 应当可构造", mode).isNotNull();
        }
    }
}