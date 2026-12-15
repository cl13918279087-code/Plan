package com.bank.cutplan.bootstrap.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.springframework.transaction.annotation.Transactional;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;

/**
 * 架构规则的可执行校验（L1–L6）。
 *
 * <p>构建失败即阻断合并。规则来源：06-详细设计 §1.3 架构约束表 + §3.3。
 * 任何一条规则被放宽都必须走 ADR，不允许在测试里加 {@code @ArchIgnore}。
 */
@AnalyzeClasses(
    packages = "com.bank.cutplan",
    // 不排除 jar：本项目其余模块在 bootstrap 的测试类路径上是 jar 形式，
    // 排掉 jar 就等于只扫 bootstrap 自己，规则会集体“空转”而假装通过。
    importOptions = {ImportOption.DoNotIncludeTests.class}
)
class ArchitectureTest {

    /** L1：domain 与 shared 不得依赖框架。 */
    @ArchTest
    static final ArchRule L1_domain_is_framework_free =
        noClasses().that().resideInAnyPackage("..domain..", "..shared..")
            .should().dependOnClassesThat().resideInAnyPackage(
                "org.springframework..",
                "com.fasterxml..",
                "org.apache.ibatis..",
                "jakarta.persistence..",
                "com.baomidou..")
            .because("L1：domain 与 shared 必须是纯 Java，框架只出现在外层");

    /** L2 + L3 + L4：分层依赖方向。 */
    @ArchTest
    static final ArchRule L2_L3_L4_layers_are_respected =
        layeredArchitecture().consideringAllDependencies()
            .optionalLayer("Bootstrap").definedBy("..bootstrap..")
            .layer("Adapter").definedBy("..adapter..")
            .layer("Application").definedBy("..application..")
            .layer("Domain").definedBy("..domain..", "..shared..")
            .layer("Infrastructure").definedBy("..infrastructure..")
            .whereLayer("Adapter").mayNotBeAccessedByAnyLayer()
            .whereLayer("Application").mayOnlyBeAccessedByLayers("Adapter", "Bootstrap")
            // 组合根（Bootstrap）必须能 new 出 infrastructure 的实现来装配端口，
            // 这不是"越过边界"，而是"在最外层把端口接上实现"。
            // 其余各层（含 Bootstrap 自身以外的所有层）依旧不得访问 infrastructure。
            .whereLayer("Infrastructure").mayOnlyBeAccessedByLayers("Bootstrap")
            .whereLayer("Domain").mayOnlyBeAccessedByLayers(
                "Application", "Infrastructure", "Adapter", "Bootstrap")
            .because("L2/L3/L4：依赖只能指向内层，adapter 不得越过 application 直接调仓储");

    /** L6：@Transactional 只能出现在 application 层。 */
    @ArchTest
    static final ArchRule L6_transactional_only_in_application =
        classes().that().areAnnotatedWith(Transactional.class)
            .should().resideInAPackage("..application..")
            .because("L6：事务边界由用例层统一把控，domain 与 adapter 不得声明事务")
            .allowEmptyShould(true);   // 骨架阶段尚无用例类，S2 起自然非空

    /** 补充：adapter 不得直接依赖 infrastructure。 */
    @ArchTest
    static final ArchRule adapter_must_not_touch_infrastructure =
        noClasses().that().resideInAPackage("..adapter..")
            .should().dependOnClassesThat().resideInAPackage("..infrastructure..")
            .because("adapter 只认 application 暴露的端口，实现细节对它是黑盒");

    /** 补充：domain 不得依赖 application。 */
    @ArchTest
    static final ArchRule domain_must_not_depend_on_application =
        noClasses().that().resideInAnyPackage("..domain..", "..shared..")
            .should().dependOnClassesThat().resideInAPackage("..application..")
            .because("内层不得反向依赖外层");

    /**
     * 补充：infrastructure 的类不得自挂 {@code @Repository}。
     *
     * <p>回归的是一个真实启动事故（P1）：八个 MyBatis 仓储实现既写了 {@code @Repository}
     * 又在组合根用 {@code @Bean} 显式装配，同一类型出现两个 Bean，应用启动即失败。
     * 本项目的装配约定是：仓储实现不挂组件注解，全部由 bootstrap 的组合根显式 new 出来——
     * 装配关系一眼可见，单测也能直接构造而不必拉 Spring 容器。
     */
    @ArchTest
    static final ArchRule infrastructure_must_not_declare_repository_beans =
        noClasses().that().resideInAPackage("..infrastructure..")
            .should().beAnnotatedWith(org.springframework.stereotype.Repository.class)
            .because("组合根已显式装配，再挂 @Repository 会造出第二个同类型 Bean，启动即失败");
}
