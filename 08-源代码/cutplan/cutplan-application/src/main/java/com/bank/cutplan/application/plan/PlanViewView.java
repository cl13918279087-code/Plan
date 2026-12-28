package com.bank.cutplan.application.plan;

import com.bank.cutplan.plan.domain.PlanView;

/**
 * 我的视图对外视图对象（需求 4.17.4，S-30c2）。
 *
 * <p>只透出 {@code id / name / criteria}：{@code ownerId} 是当前登录人自己，
 * {@code planId} 已在路径里，回显这两个字段只会让调用方以为可以拿它去查别处。
 *
 * <p>{@code criteria} 仍是 JSON 文本（与领域、库列同口径）；转成 JSON 对象是
 * 适配层的职责，应用层不绑 Jackson。
 */
public record PlanViewView(long id, String name, String criteria) {

    public static PlanViewView of(PlanView view) {
        return new PlanViewView(view.id(), view.name(), view.criteria());
    }
}
