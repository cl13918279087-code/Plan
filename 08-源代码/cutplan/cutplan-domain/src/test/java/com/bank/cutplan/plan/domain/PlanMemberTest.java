package com.bank.cutplan.plan.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 计划成员聚合根（DD-6 权限判定）。
 *
 * <p>成员的权限判定是**高频只读**路径，几乎所有写接口第一行都要问「这个人能不能改」。
 * 用例盯两件事：
 * <ul>
 *   <li><b>四档角色的权限边界</b>：EDITOR 能改任务但不能发布基线、AUDITOR 与 VIEWER
 *       在结构编辑上等价——这条边界一旦错，要么有人能发基线，要么审计员改不了本该能改的</li>
 *   <li><b>降级不删记录</b>：把成员从 EDITOR 降为 VIEWER 是改角色而不是删行，
 *       否则审计里查不到「他曾经有过编辑权」</li>
 * </ul>
 */
@DisplayName("PlanMember")
class PlanMemberTest {

    private static final long PLAN_ID = 9001L;

    @Test
    @DisplayName("新建成员：计划、用户、角色、数据范围就位，主键为空（等仓储回填）")
    void addCreatesMember() {
        PlanMember m = PlanMember.add(PLAN_ID, 44L, PlanRole.EDITOR, "11,22");

        assertThat(m.planId()).isEqualTo(PLAN_ID);
        assertThat(m.userId()).isEqualTo(44L);
        assertThat(m.role()).isEqualTo(PlanRole.EDITOR);
        assertThat(m.dataScope()).isEqualTo("11,22");
        assertThat(m.id()).isNull();
    }

    @Test
    @DisplayName("新建成员：用户与角色必填（漏了会写出「某人无名」的脏记录）")
    void addRequiresUserAndRole() {
        assertThatThrownBy(() -> PlanMember.add(PLAN_ID, null, PlanRole.EDITOR, null))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).renderMessage())
            .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.STRING)
            .contains("用户 id 不能为空");
        assertThatThrownBy(() -> PlanMember.add(PLAN_ID, 44L, null, null))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).renderMessage())
            .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.STRING)
            .contains("成员角色不能为空");
        assertThatThrownBy(() -> PlanMember.add(null, 44L, PlanRole.EDITOR, null))
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("planId");
    }

    @Test
    @DisplayName("数据范围可空：null 表示全计划可见，这是最常见的一种")
    void dataScopeMayBeNull() {
        PlanMember m = PlanMember.add(PLAN_ID, 44L, PlanRole.VIEWER, null);

        assertThat(m.dataScope()).isNull();
    }

    @Test
    @DisplayName("数据范围上限 32 字：刚好 32 通过，33 被拒（列宽约束，超了截断会串范围）")
    void dataScopeLengthLimit() {
        String exactly32 = "1".repeat(32);
        assertThat(PlanMember.add(PLAN_ID, 44L, PlanRole.VIEWER, exactly32).dataScope())
            .hasSize(32);

        assertThatThrownBy(() ->
            PlanMember.add(PLAN_ID, 44L, PlanRole.VIEWER, "1".repeat(33)))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).renderMessage())
            .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.STRING)
            .contains("32");
    }

    @Test
    @DisplayName("角色权限矩阵：OWNER 全开；EDITOR 可改结构不可管基线；VIEWER/AUDITOR 只读")
    void rolePermissionMatrix() {
        assertThat(PlanMember.add(PLAN_ID, 1L, PlanRole.OWNER, null).canEditStructure()).isTrue();
        assertThat(PlanMember.add(PLAN_ID, 1L, PlanRole.OWNER, null).canManageBaseline()).isTrue();

        PlanMember editor = PlanMember.add(PLAN_ID, 2L, PlanRole.EDITOR, null);
        assertThat(editor.canEditStructure()).isTrue();
        assertThat(editor.canManageBaseline()).as("发布/撤销基线是管理员级操作").isFalse();

        PlanMember viewer = PlanMember.add(PLAN_ID, 3L, PlanRole.VIEWER, null);
        assertThat(viewer.canEditStructure()).isFalse();
        assertThat(viewer.canManageBaseline()).isFalse();

        PlanMember auditor = PlanMember.add(PLAN_ID, 4L, PlanRole.AUDITOR, null);
        assertThat(auditor.canEditStructure()).as("审计角色只读，与 VIEWER 在结构编辑上等价").isFalse();
        assertThat(auditor.canManageBaseline()).isFalse();
    }

    @Test
    @DisplayName("降级为 VIEWER 是改角色而非删记录：审计要能查到「他曾有编辑权」")
    void downgradeChangesRoleNotRecord() {
        PlanMember m = PlanMember.add(PLAN_ID, 44L, PlanRole.EDITOR, null);
        m.restoreIdentity(7L);

        m.changeRole(PlanRole.VIEWER);

        assertThat(m.role()).isEqualTo(PlanRole.VIEWER);
        assertThat(m.canEditStructure()).isFalse();
        assertThat(m.id()).as("记录仍在，主键不变").isEqualTo(7L);
    }

    @Test
    @DisplayName("改角色为 null 被拒：角色是权限判定的唯一依据，null 会让整条判定失效")
    void changeRoleRejectsNull() {
        PlanMember m = PlanMember.add(PLAN_ID, 44L, PlanRole.EDITOR, null);

        assertThatThrownBy(() -> m.changeRole(null))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10001);
        assertThat(m.role()).isEqualTo(PlanRole.EDITOR);
    }

    @Test
    @DisplayName("改数据范围：可在限定与全计划之间来回切；超长仍被拒且旧值保留")
    void changeDataScopeSwitchesBothWays() {
        PlanMember m = PlanMember.add(PLAN_ID, 44L, PlanRole.EDITOR, "11,22");

        m.changeDataScope(null);
        assertThat(m.dataScope()).isNull();

        m.changeDataScope("33");
        assertThat(m.dataScope()).isEqualTo("33");

        assertThatThrownBy(() -> m.changeDataScope("9".repeat(33)))
            .isInstanceOf(BusinessException.class);
        assertThat(m.dataScope()).as("被拒时不半途改掉旧值").isEqualTo("33");
    }

    @Test
    @DisplayName("仓储还原主键：只回填 id，不动角色与范围")
    void restoreIdentityOnlySetsId() {
        PlanMember m = PlanMember.add(PLAN_ID, 44L, PlanRole.AUDITOR, "11");

        m.restoreIdentity(123L);

        assertThat(m.id()).isEqualTo(123L);
        assertThat(m.role()).isEqualTo(PlanRole.AUDITOR);
        assertThat(m.dataScope()).isEqualTo("11");
    }
}
