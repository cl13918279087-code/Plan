package com.bank.cutplan.task.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * T-S2-01：依赖实体的规则。
 */
class DependencyTest {

    @Nested
    @DisplayName("创建")
    class Create {

        @Test
        void 正常创建并保留负滞后() {
            Dependency dep = Dependency.create(1L, 10L, 20L, DepType.FS, -120);

            assertThat(dep.id()).isNull();
            assertThat(dep.planId()).isEqualTo(1L);
            assertThat(dep.predecessorId()).isEqualTo(10L);
            assertThat(dep.successorId()).isEqualTo(20L);
            assertThat(dep.depType()).isEqualTo(DepType.FS);
            // 负 lag = 提前，割接压缩窗口的常规手段，必须允许
            assertThat(dep.lagMinutes()).isEqualTo(-120);
        }

        @Test
        void 自环立即拒绝() {
            assertThatThrownBy(() -> Dependency.create(1L, 10L, 10L, DepType.FS, 0))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(com.bank.cutplan.shared.ErrorCode.E30301);
        }

        @Test
        void 只支持FS() {
            assertThatThrownBy(() -> Dependency.create(1L, 10L, 20L, "SS", 0))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(com.bank.cutplan.shared.ErrorCode.E10001);
        }

        @Test
        void 计划为空拒绝() {
            assertThatThrownBy(() -> Dependency.create(null, 10L, 20L, DepType.FS, 0))
                .isInstanceOf(NullPointerException.class);
        }
    }

    @Nested
    @DisplayName("还原与判定")
    class RestoreAndQuery {

        @Test
        void 仓储还原保留主键() {
            Dependency dep = Dependency.restore(99L, 1L, 10L, 20L, DepType.FS, 30);

            assertThat(dep.id()).isEqualTo(99L);
            assertThat(dep.lagMinutes()).isEqualTo(30);
        }

        @Test
        void 方向判定() {
            Dependency dep = Dependency.create(1L, 10L, 20L, DepType.FS, 0);

            assertThat(dep.comesFrom(10L)).isTrue();
            assertThat(dep.comesFrom(20L)).isFalse();
            assertThat(dep.pointsTo(20L)).isTrue();
            assertThat(dep.pointsTo(10L)).isFalse();
        }

        @Test
        void 内部边判定用于删子树时区分内外依赖() {
            Dependency internal = Dependency.create(1L, 10L, 11L, DepType.FS, 0);
            Dependency externalIn = Dependency.create(1L, 5L, 11L, DepType.FS, 0);

            Set<Long> subtree = Set.of(10L, 11L);
            assertThat(internal.isInternalTo(subtree)).isTrue();
            assertThat(externalIn.isInternalTo(subtree)).isFalse();
        }
    }
}
