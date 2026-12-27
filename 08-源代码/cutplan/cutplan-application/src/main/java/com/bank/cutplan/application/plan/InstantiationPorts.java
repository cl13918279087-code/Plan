package com.bank.cutplan.application.plan;

import com.bank.cutplan.meta.domain.repository.CustomFieldRepository;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import java.util.Objects;

/**
 * 模板实例化第三段（依赖边 / 成员 / 自定义字段定义落库）所需的三个写端口（S-20b3b2b3b）。
 *
 * <p>存在的唯一理由同 {@link TemplateSources}：checkstyle {@code ParameterNumber} 上限 7。
 * 实例化服务原有 6 个构造参数，再加三个仓储就 9 个超限，故按「骨架附属结构写端口」聚合成
 * 一个不可变参数对象；不为凑数把仓储换成 {@code Object}，也不做静态服务定位。
 *
 * <p>刻意与 {@code TemplateSources}（六个<b>读</b>来源）分开：实例化只需要写端口，
 * 混用会让「导出侧多接一个只读来源」被迫带上实例化不需要的依赖。
 */
public record InstantiationPorts(DependencyRepository dependencies, PlanMemberRepository members,
                                 CustomFieldRepository fields) {

    public InstantiationPorts {
        Objects.requireNonNull(dependencies, "dependencies");
        Objects.requireNonNull(members, "members");
        Objects.requireNonNull(fields, "fields");
    }
}
