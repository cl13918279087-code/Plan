package com.bank.cutplan.application.plan;

import com.bank.cutplan.plan.domain.TemplateStructure;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.util.Map;
import java.util.Objects;

/**
 * 套用模板实例化的第一段产物（需求 4.22，S-20b3b2b1）。
 *
 * <p>本段只落「计划 + 默认日历」两行，并给出按新窗口推算好的任务时间窗；
 * 任务树/依赖/成员/字段定义由后续切片落库，故这里带着 {@code ref → 时间窗} 交接，
 * 而不是把推算结果丢掉让下一段重算（重算就要重读日历那一刻的状态，可能已被改）。
 *
 * @param planPk          新计划主键
 * @param calendarId      新计划默认日历主键（已回写到 {@code plan.calendar_id}）
 * @param templateKey     来源模板标识
 * @param templateVersion 实际读到并据以实例化的模板版本（快照口径，供审计/展示）
 * @param windows         模板任务 {@code ref → 新窗口下的计划时间窗}
 * @param structure       本次据以实例化的骨架快照（S-20b3b2b2 增）：任务树落库要读任务名/
 *                        工期/里程碑/父子关系，带着它就不用再按版本回查模板重解析一遍
 *                        （回查期间模板可能又被换成新版本或被软删）
 */
public record InstantiatedPlan(long planPk, long calendarId, String templateKey,
                               int templateVersion, Map<String, TimeRange> windows,
                               TemplateStructure structure) {

    public InstantiatedPlan {
        Objects.requireNonNull(templateKey, "templateKey");
        windows = Map.copyOf(Objects.requireNonNull(windows, "windows"));
        Objects.requireNonNull(structure, "structure");
    }
}
