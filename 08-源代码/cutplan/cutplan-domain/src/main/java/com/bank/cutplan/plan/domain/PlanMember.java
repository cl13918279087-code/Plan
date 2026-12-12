package com.bank.cutplan.plan.domain;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.Objects;

/**
 * 计划成员。独立聚合根：成员数量可达数十，且判权限是高频只读操作，
 * 不适合塞进 {@link Plan} 一起载入。
 *
 * <p>同一用户在同一个计划里只有一个角色（DDL 上有 uk_plan_member）。
 * 多角色需求靠"取最高权限"表达，不靠堆记录——堆记录会让审计口径分裂。
 */
public class PlanMember {

    private Long id;
    private Long planId;
    private Long userId;
    private PlanRole role;
    private String dataScope;

    protected PlanMember() {
    }

    public static PlanMember add(Long planId, Long userId, PlanRole role, String dataScope) {
        Objects.requireNonNull(planId, "planId");
        if (userId == null) {
            throw new BusinessException(ErrorCode.E10001, "用户 id 不能为空");
        }
        if (role == null) {
            throw new BusinessException(ErrorCode.E10001, "成员角色不能为空");
        }
        PlanMember m = new PlanMember();
        m.planId = planId;
        m.userId = userId;
        m.role = role;
        m.changeDataScope(dataScope);
        return m;
    }

    /** 改角色。降级为 VIEWER 等价于收回编辑权，不删记录以便保留审计线索。 */
    public void changeRole(PlanRole newRole) {
        if (newRole == null) {
            throw new BusinessException(ErrorCode.E10001, "成员角色不能为空");
        }
        this.role = newRole;
    }

    /**
     * 数据范围，如限定某几个系统或阶段（逗号分隔的 id）。
     * 为 null 表示全计划可见。这是"行级可见性"的最小实现，
     * 不做复杂规则引擎：割接计划的实际颗粒度只需要系统/阶段两级。
     */
    public void changeDataScope(String scope) {
        if (scope != null && scope.length() > 32) {
            throw new BusinessException(ErrorCode.E10001, "数据范围标识不能超过 32 字");
        }
        this.dataScope = scope;
    }

    public boolean canEditStructure() {
        return role.canEditStructure();
    }

    public boolean canManageBaseline() {
        return role.canManageBaseline();
    }

    public Long id() {
        return id;
    }

    public Long planId() {
        return planId;
    }

    public Long userId() {
        return userId;
    }

    public PlanRole role() {
        return role;
    }

    public String dataScope() {
        return dataScope;
    }

    /** 仅供仓储还原。 */
    public void restoreIdentity(Long id) {
        this.id = id;
    }
}