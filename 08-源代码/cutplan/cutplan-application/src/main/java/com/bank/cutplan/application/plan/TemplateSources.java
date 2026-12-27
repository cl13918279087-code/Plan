package com.bank.cutplan.application.plan;

import com.bank.cutplan.meta.domain.repository.CustomFieldRepository;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.util.Objects;

/**
 * 模板导出所需的六个只读来源（需求 4.22，S-20b2c）。
 *
 * <p>存在的唯一理由是 checkstyle {@code ParameterNumber} 上限 7：服务构造参数原本 6 个，
 * 再加成员/自定义字段两个仓储就 8 个超限。这里按「导出/读取源」聚合为一个不可变参数对象，
 * 不为凑数把仓储换成 {@code Object} 或从 Spring 上下文里现取。
 */
public record TemplateSources(PlanRepository plans, TaskRepository tasks,
                              DependencyRepository dependencies, PlanCalendarRepository calendars,
                              PlanMemberRepository members, CustomFieldRepository fields) {

    public TemplateSources {
        Objects.requireNonNull(plans, "plans");
        Objects.requireNonNull(tasks, "tasks");
        Objects.requireNonNull(dependencies, "dependencies");
        Objects.requireNonNull(calendars, "calendars");
        Objects.requireNonNull(members, "members");
        Objects.requireNonNull(fields, "fields");
    }
}
