package com.bank.cutplan.adapter.web.common;

import com.bank.cutplan.io.domain.repository.ExportJobRepository;
import com.bank.cutplan.io.domain.repository.ImportJobRepository;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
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
 *   <li>挂上计划级授权拦截器——授权写在拦截器里而不是每个控制器里。
 *       T-S5-05 只拦了 {@code /api/v1/plans/**}，T-S5-06 实跑发现改／删任务、上锁、
 *       增删依赖、应用导入这些接口在 {@code /tasks/**}、{@code /exports/**}、
 *       {@code /imports/**} 下可被陌生人直接调；现在是 {@code /api/v1/**} 全量注册，
 *       由拦截器自己从 taskPk / jobId 反查所属计划，解不出计划才放行
 *       （如健康检查、登录回调这类非计划接口）。</li>
 *   <li>统一加安全响应头——等保三级测评里这几项是必查项，缺了要写整改</li>
 * </ul>
 */
@Configuration
public class WebSecurityConfig implements WebMvcConfigurer {

    private final PlanMemberRepository memberRepository;
    private final PlanRepository planRepository;
    private final TaskRepository taskRepository;
    private final ExportJobRepository exportJobRepository;
    private final ImportJobRepository importJobRepository;
    private final String mode;
    private final String userHeader;

    public WebSecurityConfig(
        PlanMemberRepository memberRepository,
        PlanRepository planRepository,
        TaskRepository taskRepository,
        ExportJobRepository exportJobRepository,
        ImportJobRepository importJobRepository,
        // 不带默认值（D-23 的改进项）：默认值只在 application.yml 定义一处。
        // 两处都写默认值时，两边一旦不一致，就会出现「按 yml 跑是 audit、按代码
        // 默认跑是 enforce」这种谁都没改却行为相反的情况；缺失即启动失败，
        // 比静默取一个没人校对过的默认值安全。
        @Value("${cutplan.security.plan-access}") String mode,
        @Value("${cutplan.security.user-header}") String userHeader) {
        this.memberRepository = memberRepository;
        this.planRepository = planRepository;
        this.taskRepository = taskRepository;
        this.exportJobRepository = exportJobRepository;
        this.importJobRepository = importJobRepository;
        this.mode = mode;
        this.userHeader = userHeader;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new PlanAccessInterceptor(memberRepository, planRepository,
                taskRepository, exportJobRepository, importJobRepository,
                PlanAccessInterceptor.Mode.parse(mode), userHeader))
            .addPathPatterns("/api/v1/**");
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
