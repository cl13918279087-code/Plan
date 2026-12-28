package com.bank.cutplan.plan.domain;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;

/**
 * 我的视图（需求 4.17.4，S-30c）。
 *
 * <p><b>每人一份、只读</b>（Q30-1 方案 A）：{@code ownerId} 是唯一可见性边界——
 * 别人存的视图你看不到、也改不了；本人对自己那份可覆盖保存与删除。
 * 这里刻意没有 {@code shared} 字段：留一个恒为 false 的开关，下一个人就会以为它能用。
 *
 * <p>{@code criteria} 保持为 JSON 文本（前端筛选条件的原样快照）：服务端只保证「是对象」，
 * 不解析字段。一旦在这里把 keyword/status/... 拆成列，前端的条件形状就变成后端的兼容负担，
 * 前端每加一个条件都要改库与接口。
 */
public final class PlanView {

    private static final int NAME_MAX = 100;

    private final Long id;
    private final long planId;
    private final long ownerId;
    private final String name;
    private final String criteria;

    private PlanView(Long id, long planId, long ownerId, String name, String criteria) {
        this.id = id;
        this.planId = planId;
        this.ownerId = ownerId;
        this.name = name;
        this.criteria = criteria;
    }

    /**
     * 新建待写视图。
     *
     * @param criteria 条件快照，必须是 JSON 对象文本（与 ck_plan_view_criteria 同口径）
     */
    public static PlanView create(long planId, long ownerId, String name, String criteria) {
        return of(null, planId, ownerId, name, criteria);
    }

    /** 从持久化还原。 */
    public static PlanView restore(long id, long planId, long ownerId, String name, String criteria) {
        return of(id, planId, ownerId, name, criteria);
    }

    private static PlanView of(Long id, long planId, long ownerId, String name, String criteria) {
        String n = name == null ? "" : name.trim();
        // 空名会让视图中「点名字没反应」且无法在列表里指认，直接拒而不是存一个匿名视图
        if (n.isEmpty()) {
            throw new BusinessException(ErrorCode.E10001, "视图名称不能为空");
        }
        if (n.length() > NAME_MAX) {
            throw new BusinessException(ErrorCode.E10001, "视图名称过长（最多 100 字）");
        }
        String c = criteria == null ? "" : criteria.trim();
        // 只认对象：数组/标量取出来无法还原成一套条件，存了也是坏数据
        if (!c.startsWith("{") || !c.endsWith("}")) {
            throw new BusinessException(ErrorCode.E10001, "视图条件必须是 JSON 对象");
        }
        return new PlanView(id, planId, ownerId, n, c);
    }

    /** 覆盖保存本人同名视图时用：只换条件，身份与名字不变。 */
    public PlanView withCriteria(String nextCriteria) {
        return of(id, planId, ownerId, name, nextCriteria);
    }

    public Long id() {
        return id;
    }

    public long planId() {
        return planId;
    }

    public long ownerId() {
        return ownerId;
    }

    public String name() {
        return name;
    }

    public String criteria() {
        return criteria;
    }
}