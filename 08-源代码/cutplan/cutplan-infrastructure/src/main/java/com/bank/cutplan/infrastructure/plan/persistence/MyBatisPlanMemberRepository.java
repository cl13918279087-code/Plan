package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.plan.domain.PlanMember;
import com.bank.cutplan.plan.domain.PlanRole;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.Objects;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 计划成员仓储实现（T-S4-05；S-20b2b 增成员列表）。
 */
public class MyBatisPlanMemberRepository implements PlanMemberRepository {

    private final PlanMemberMapper mapper;

    public MyBatisPlanMemberRepository(PlanMemberMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<PlanRole> findRole(long planId, long userId) {
        return Optional.ofNullable(mapper.toRole(mapper.findRole(planId, userId)));
    }

    /**
     * 列出计划全部成员。
     *
     * <p>角色字符串认不出来的行直接跳过（与 {@link #findRole} 同口径：未知角色=无权限）。
     * 库上有 {@code ck_member_role} 兜底，正常路径不会出现这种行；
     * 若将来放开 CHECK 约束或做数据迁移，必须回来补测「脏角色行被跳过」这一分支。
     */
    @Override
    public List<PlanMember> listByPlan(long planId) {
        List<PlanMemberMapper.MemberRow> rows = mapper.listByPlan(planId);
        List<PlanMember> members = new ArrayList<>();
        if (rows == null) {
            return members;
        }
        for (PlanMemberMapper.MemberRow row : rows) {
            PlanRole role = mapper.toRole(row.role);
            if (role == null) {
                continue;
            }
            PlanMember m = PlanMember.add(row.planId, row.userId, role, row.dataScope);
            m.restoreIdentity(row.id);
            members.add(m);
        }
        return members;
    }

    @Override
    public long insert(PlanMember member, long operatorId) {
        Objects.requireNonNull(member, "member");
        if (member.planId() == null) {
            throw new BusinessException(ErrorCode.E10001, "成员必须挂在计划上");
        }
        PlanMemberMapper.MemberInsertRow row = new PlanMemberMapper.MemberInsertRow();
        row.planId = member.planId();
        row.userId = member.userId();
        row.role = member.role().name();
        row.dataScope = member.dataScope();
        int affected = mapper.insert(row, operatorId);
        if (affected != 1 || row.id == null) {
            // 插入未生效或未回填主键：此时新计划成员表缺行且调用方拿不到身份，必须当场报错
            throw new IllegalStateException("成员创建未生效：affected=" + affected
                + ", id=" + row.id);
        }
        member.restoreIdentity(row.id);
        return row.id;
    }
}
