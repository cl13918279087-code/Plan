package com.bank.cutplan.application.plan;

import com.bank.cutplan.task.domain.model.TimeRange;
import java.util.Map;
import java.util.Objects;
import org.springframework.transaction.annotation.Transactional;

/**
 * 套用模板建计划·整链入口（需求 4.22，切片 S-20b3b2b3c）。
 *
 * <p>为什么要单独有这个类：实例化三段（计划+日历 / 任务树 / 依赖·成员·字段）
 * 各自标了 {@code @Transactional}，但那是「以代理调用」才生效的。
 * 若让控制器直接连调三次，三次调用各开各的事务——第二段炸掉时第一段已经提交，
 * 库里会留下一份只有计划和日历、没有任务行的半成品，且没有任何回滚。
 * 放在独立 bean 里由 Spring 代理接管，三段才真的同事务成败。
 *
 * <p>本类不做任何口径决定：编号、窗口、默认日历等规则全在三段里，
 * 这里只负责「按顺序调完、把可展示的结果聚合出来」。
 */
public class TemplatePlanCreationService {

    private final PlanTemplateInstantiationService instantiationService;

    public TemplatePlanCreationService(PlanTemplateInstantiationService instantiationService) {
        this.instantiationService = Objects.requireNonNull(instantiationService,
            "instantiationService");
    }

    /**
     * 整链实例化：计划 + 默认日历 + 任务树 + 依赖边 + 成员 + 自定义字段定义。
     *
     * @param templateKey 模板标识
     * @param newPlanCode 新计划编号（全局唯一，撞号抛 {@code E20005}）
     * @param newPlanName 新计划名称
     * @param batchNo     投产批次
     * @param window      新计划投产窗口（非空）
     * @param operatorId  操作人
     * @return 新计划主键、日历主键、模板版本与落库任务数
     */
    @Transactional
    public CreationResult instantiate(String templateKey, String newPlanCode, String newPlanName,
                                      String batchNo, TimeRange window, long operatorId) {
        InstantiatedPlan created = instantiationService.instantiate(templateKey, newPlanCode,
            newPlanName, batchNo, window, operatorId);
        Map<String, Long> pkByRef = instantiationService.materializeTasks(created, operatorId);
        instantiationService.materializeStructure(created, pkByRef, operatorId);
        return new CreationResult(created.planPk(), created.calendarId(), created.templateKey(),
            created.templateVersion(), pkByRef.size());
    }

    /**
     * 整链实例化结果（直接作 JSON 契约）。
     *
     * <p>{@code taskCount} 取「任务树回传的主键表条数」，不是骨架里的 tasks 列表长度：
     * 后者可能与真正落库的条数不一致（例如将来加了按条件跳过），
     * 以落库结果为准才不会对前端说谎。
     */
    public record CreationResult(long planPk, long calendarId, String templateKey,
                                 int templateVersion, int taskCount) {
    }
}
