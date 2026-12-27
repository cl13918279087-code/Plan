package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.plan.domain.PlanRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 成员角色还原（T-S4-05）。
 *
 * <p>盯住「未知角色降级为无权限」：这里一旦把陌生字符串猜成 OWNER/EDITOR，
 * 导入侧就会给一个本不该有编辑权的人放行，而且失败是静默的。
 */
class PlanMemberMapperRoleTest {

    private final PlanMemberMapper mapper = new PlanMemberMapper() {
        @Override
        public String findRole(long planId, long userId) {
            return null;
        }

        @Override
        public java.util.List<MemberRow> listByPlan(long planId) {
            return java.util.List.of();
        }

        @Override
        public int insert(MemberInsertRow row, long operatorId) {
            throw new UnsupportedOperationException("角色还原测试不写库");
        }
    };

    @Test
    @DisplayName("库里没记录（null）→ 无角色")
    void nullBecomesNoRole() {
        assertThat(mapper.toRole(null)).isNull();
    }

    @Test
    @DisplayName("认识的四个角色原样还原")
    void knownRolesAreParsed() {
        assertThat(mapper.toRole("OWNER")).isEqualTo(PlanRole.OWNER);
        assertThat(mapper.toRole("EDITOR")).isEqualTo(PlanRole.EDITOR);
        assertThat(mapper.toRole("VIEWER")).isEqualTo(PlanRole.VIEWER);
        assertThat(mapper.toRole("AUDITOR")).isEqualTo(PlanRole.AUDITOR);
    }

    @Test
    @DisplayName("陌生角色（大小写不符、脏值）→ 无角色，绝不当成有权限的角色")
    void unknownRoleBecomesNoRole() {
        assertThat(mapper.toRole("owner")).isNull();
        assertThat(mapper.toRole("TEMP_EDITOR")).isNull();
        assertThat(mapper.toRole("")).isNull();
    }
}
