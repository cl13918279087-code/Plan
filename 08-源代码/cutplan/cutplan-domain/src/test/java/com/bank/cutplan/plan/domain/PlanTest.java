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