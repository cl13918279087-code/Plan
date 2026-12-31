package com.bank.cutplan.plan.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class PlanTest {

    private static final Instant T0 = Instant.parse("2026-12-20T00:00:00Z");

    private static Plan plan() {
        return Plan.create("PC-2026-12", "12月投产割接",
            "BATCH-2026-12", TimeRange.of(T0, T0.plusSeconds(86400)), 7L);
    }

    private static ErrorCode codeOf(Runnable r) {
        try {
            r.run();
            return null;
        } catch (BusinessException e) {
            return e.code();
        }
    }

    @Nested
    @DisplayName("创建与校验")
    class Creation {

        @Test
        void 正常创建() {
            Plan p = plan();
            assertThat(p.planCode()).isEqualTo("PC-2026-12");
            assertThat(p.status()).isEqualTo(PlanStatus.DRAFT);
            assertThat(p.planVersion()).isZero();
            assertThat(p.calendarId()).isEqualTo(7L);
        }

        @Test
        void 编码含非法字符被拒() {
            assertThatThrownBy(() -> Plan.create("PC 2026/12", "x", "b",
                TimeRange.of(T0, T0.plusSeconds(60)), 1L))
                .isInstanceOf(BusinessException.class);
        }

        @Test
        void 计划窗口为空被拒() {
            assertThat(codeOf(() -> Plan.create("PC1", "x", "b", null, 1L)))
                .isEqualTo(ErrorCode.E20003);
        }

        @Test
        void 日历为空被拒() {
            assertThat(codeOf(() -> Plan.create("PC1", "x", "b",
                TimeRange.of(T0, T0.plusSeconds(60)), null)))
                .isEqualTo(ErrorCode.E20004);
        }
    }

    @Nested
    @DisplayName("状态机")
    class StateMachine {

        @Test
        void 只能逐级推进() {
            Plan p = plan();
            p.advanceTo(PlanStatus.REVIEW);
            assertThat(p.status()).isEqualTo(PlanStatus.REVIEW);
            p.advanceTo(PlanStatus.APPROVED);
            assertThat(p.status()).isEqualTo(PlanStatus.APPROVED);
        }

        @Test
        void 跳到终态被拒() {
            assertThat(codeOf(() -> plan().advanceTo(PlanStatus.ARCHIVED)))
                .isEqualTo(ErrorCode.E20001);
        }

        @Test
        void 不允许倒退() {
            Plan p = plan();
            p.advanceTo(PlanStatus.REVIEW);
            assertThat(codeOf(() -> p.advanceTo(PlanStatus.DRAFT)))
                .isEqualTo(ErrorCode.E20001);
        }

        @Test
        void 已批复计划禁止结构变更() {
            Plan p = plan();
            p.advanceTo(PlanStatus.REVIEW);
            p.advanceTo(PlanStatus.APPROVED);
            assertThat(p.status().allowsStructuralChange()).isFalse();
            assertThat(codeOf(p::ensureStructuralChangeAllowed))
                .isEqualTo(ErrorCode.E30212);
        }

        @Test
        void 草稿可结构变更() {
            plan().ensureStructuralChangeAllowed();
        }
    }

    @Nested
    @DisplayName("属性维护")
    class Attributes {

        @Test
        void 名称不能为空_也不能超长() {
            Plan p = plan();
            assertThat(codeOf(() -> p.rename(null))).isEqualTo(ErrorCode.E10001);
            assertThat(codeOf(() -> p.rename("  "))).isEqualTo(ErrorCode.E10001);
            assertThat(codeOf(() -> p.rename("名".repeat(201)))).isEqualTo(ErrorCode.E10001);
            // 边界：正好 200 字可以存
            p.rename("名".repeat(200));
            assertThat(p.planName()).hasSize(200);
            // 语义确认：长度按**原文**算，所以在 200 字前后加空格会被当成超长拒掉。
            // 这不算缺陷（名单录入不会故意加空格），但要知道它不先 trim 再量
            assertThat(codeOf(() -> p.rename("  " + "名".repeat(198) + "  ")))
                .isEqualTo(ErrorCode.E10001);
            // 正常带空格的名称则会被 trim 后保存（否则库里比对名称会差一个空格）
            p.rename("  12月投产割接  ");
            assertThat(p.planName()).isEqualTo("12月投产割接");
        }

        @Test
        void 批次不能为空_首尾空格被去掉() {
            Plan p = plan();
            assertThat(codeOf(() -> p.changeBatch(null))).isEqualTo(ErrorCode.E10001);
            assertThat(codeOf(() -> p.changeBatch("   "))).isEqualTo(ErrorCode.E10001);
            p.changeBatch("  BATCH-2027-01  ");
            assertThat(p.batchNo()).isEqualTo("BATCH-2027-01");
        }

        @Test
        void 批次超过32字要拒_库列只容得下32字() {
            Plan p = plan();
            // S-90：plan.batch_no varchar(32)，领域不拦就会在插入时被库拒成 500
            assertThat(codeOf(() -> p.changeBatch("批".repeat(33)))).isEqualTo(ErrorCode.E10001);
            // 边界：正好 32 字存得下（先 trim 再量，首尾空格不占列宽）
            p.changeBatch("  " + "批".repeat(32) + "  ");
            assertThat(p.batchNo()).hasSize(32);
            // 上一次超长被拒不得把旧值改掉
            assertThat(p.batchNo()).isEqualTo("批".repeat(32));
        }

        @Test
        void 备注可空_但超长要拒() {
            Plan p = plan();
            assertThat(p.remark()).isNull();
            p.changeRemark(null);
            assertThat(p.remark()).isNull();
            assertThat(codeOf(() -> p.changeRemark("备".repeat(1001))))
                .isEqualTo(ErrorCode.E10001);
            // 边界：正好 1000 字存得下（现场笔记经常写到上限附近）
            p.changeRemark("备".repeat(1000));
            assertThat(p.remark()).hasSize(1000);
        }

        @Test
        void 删改窗口与日历后能读回新值() {
            Plan p = plan();
            Instant until = T0.plusSeconds(7200);
            p.changeCutoverWindow(TimeRange.of(T0, until));
            p.changeCalendar(9L);

            assertThat(p.cutoverWindow().start()).isEqualTo(T0);
            assertThat(p.cutoverWindow().finish()).isEqualTo(until);
            assertThat(p.calendarId()).isEqualTo(9L);
        }
    }

    @Nested
    @DisplayName("软删除与结构变更闸门")
    class Deletion {

        @Test
        void 已删除计划连结构变更都不允许_且报的是删除而不是状态() {
            Plan p = plan();
            assertThat(p.isDeleted()).isFalse();
            p.markDeleted();

            assertThat(p.isDeleted()).isTrue();
            // 关键：即使状态仍是 DRAFT（可改），已删计划也必须先拦在删除这条上，
            // 否则会得到一个指向不存在计划的“可编辑”入口
            assertThat(p.status()).isEqualTo(PlanStatus.DRAFT);
            assertThat(p.status().allowsStructuralChange()).isTrue();
            assertThat(codeOf(p::ensureStructuralChangeAllowed)).isEqualTo(ErrorCode.E20002);
        }
    }

    @Nested
    @DisplayName("持久化还原")
    class Restore {

        @Test
        void 还原身份后状态与版本都要回来_否则会被当成新计划重推一遍状态机() {
            Plan p = plan();
            p.restoreIdentity(42L, PlanStatus.APPROVED, 7L);

            assertThat(p.id()).isEqualTo(42L);
            assertThat(p.status()).isEqualTo(PlanStatus.APPROVED);
            assertThat(p.planVersion()).isEqualTo(7L);
            // 版本好容易回错：还原成 APPROVED 就必须一并回到“禁止结构变更”
            assertThat(codeOf(p::ensureStructuralChangeAllowed)).isEqualTo(ErrorCode.E30212);
        }
    }

    @Nested
    @DisplayName("版本号")
    class Versioning {

        @Test
        void 自增单调() {
            Plan p = plan();
            p.bumpVersion();
            p.bumpVersion();
            assertThat(p.planVersion()).isEqualTo(2L);
        }
    }
}