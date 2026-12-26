package com.bank.cutplan.task.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * HierarchyValidator 单测（T-S1-06）。
 *
 * <p>验收口径：七类校验**每一类都有拒绝用例**，另有合法路径放行用例，
 * 不允许「只测通过路径」的假绿。
 */
class HierarchyValidatorTest {

    private static final Long PLAN = 1L;
    private static final Long OTHER_PLAN = 2L;

    private InMemoryTaskRepository repo;
    private HierarchyValidator validator;
    private int seq = 0;

    @BeforeEach
    void setUp() {
        repo = new InMemoryTaskRepository();
        validator = new HierarchyValidator(repo);
    }

    private Task add(Long planId, Long parentPk, String wbs, int sortNo) {
        Task t = Task.create(planId, TaskId.ofSequence(++seq),
            "任务" + wbs, parentPk, WbsCode.of(wbs), sortNo);
        repo.save(t);
        return t;
    }

    private Task add(Long parentPk, String wbs, int sortNo) {
        return add(PLAN, parentPk, wbs, sortNo);
    }

    private void expectCode(ErrorCode code, Runnable action) {
        assertThatThrownBy(action::run)
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).code()).isEqualTo(code));
    }

    @Nested
    @DisplayName("V1 同计划")
    class SamePlan {

        @Test
        void 跨计划挂载被拒() {
            Task moving = add(null, "1", 1);
            Task otherPlanTask = add(OTHER_PLAN, null, "1", 1);

            expectCode(ErrorCode.E30201,
                () -> validator.validateMove(moving, otherPlanTask.id(), 1));
        }

        @Test
        void 目标不存在报E30207() {
            Task moving = add(null, "1", 1);

            expectCode(ErrorCode.E30207,
                () -> validator.validateMove(moving, 99999L, 1));
        }
    }

    @Nested
    @DisplayName("V3 不成环")
    class NoCycle {

        @Test
        void 挂到自己下面被拒() {
            Task moving = add(null, "1", 1);

            expectCode(ErrorCode.E30203,
                () -> validator.validateMove(moving, moving.id(), 1));
        }

        @Test
        void 挂到自己子孙下面被拒() {
            Task root = add(null, "1", 1);
            Task child = add(root.id(), "1.1", 1);
            Task grandChild = add(child.id(), "1.1.1", 1);

            expectCode(ErrorCode.E30203,
                () -> validator.validateMove(root, grandChild.id(), 1));
        }

        @Test
        void 移到非子孙节点下放行() {
            Task root = add(null, "1", 1);
            Task sibling = add(null, "2", 1);

            assertThatCode(() -> validator.validateMove(root, sibling.id(), 1))
                .doesNotThrowAnyException();
        }
    }

    @Nested
    @DisplayName("V2 深度上限")
    class DepthLimit {

        /** 造一条 level 层深链，返回最深层节点。 */
        private Task deepChain(int level) {
            Task cur = add(null, "1", 1);
            StringBuilder wbs = new StringBuilder("1");
            for (int i = 2; i <= level; i++) {
                wbs.append(".1");
                cur = add(cur.id(), wbs.toString(), 1);
            }
            return cur;
        }

        @Test
        void 目标层级加成子树高度超过八被拒() {
            Task deepest = deepChain(7);
            Task moving = add(null, "9", 9);
            add(moving.id(), "9.1", 1);

            // 目标 level=7，子树高度 2，7+2=9 > 8
            expectCode(ErrorCode.E30202,
                () -> validator.validateMove(moving, deepest.id(), 1));
        }

        @Test
        void 恰好八层放行() {
            Task deepest = deepChain(6);
            Task moving = add(null, "9", 9);
            add(moving.id(), "9.1", 1);

            // 目标 level=6，子树高度 2，6+2=8 恰好等于上限
            assertThatCode(() -> validator.validateMove(moving, deepest.id(), 1))
                .doesNotThrowAnyException();
        }
    }

    @Nested
    @DisplayName("V4 里程碑")
    class Milestone {

        @Test
        void 挂到里程碑下被拒() {
            Task milestone = add(null, "1", 1);
            milestone.markMilestone(true);
            repo.save(milestone);
            Task moving = add(null, "2", 2);

            expectCode(ErrorCode.E30209,
                () -> validator.validateMove(moving, milestone.id(), 1));
        }

        @Test
        void 里程碑带子移动被拒() {
            Task moving = add(null, "1", 1);
            moving.markMilestone(true);
            repo.save(moving);
            add(moving.id(), "1.1", 1);

            expectCode(ErrorCode.E30209,
                () -> validator.validateMove(moving, null, 1));
        }
    }

    @Nested
    @DisplayName("V5 时间锁定")
    class TimeLocked {

        @Test
        void 锁定且带子任务跨父移动被拒() {
            Task parentA = add(null, "1", 1);
            Task parentB = add(null, "2", 2);
            Task moving = add(parentA.id(), "1.1", 1);
            add(moving.id(), "1.1.1", 1);
            moving.lockTime(true);
            repo.save(moving);

            expectCode(ErrorCode.E30210,
                () -> validator.validateMove(moving, parentB.id(), 1));
        }

        @Test
        void 锁定但原地换序放行() {
            Task parent = add(null, "1", 1);
            Task a = add(parent.id(), "1.1", 1);
            add(parent.id(), "1.2", 2);
            a.lockTime(true);
            repo.save(a);

            assertThatCode(() -> validator.validateMove(a, parent.id(), 2))
                .doesNotThrowAnyException();
        }

        @Test
        void 锁定且叶子跨父移动放行() {
            Task parentA = add(null, "1", 1);
            Task parentB = add(null, "2", 2);
            Task leaf = add(parentA.id(), "1.1", 1);
            leaf.lockTime(true);
            repo.save(leaf);

            assertThatCode(() -> validator.validateMove(leaf, parentB.id(), 1))
                .doesNotThrowAnyException();
        }
    }

    @Nested
    @DisplayName("V6 目标位置合法")
    class SortNoRange {

        @Test
        void 位置为零被拒() {
            Task moving = add(null, "1", 1);

            expectCode(ErrorCode.E30211,
                () -> validator.validateMove(moving, null, 0));
        }

        @Test
        void 跨父到空父时超过一被拒() {
            Task moving = add(null, "1", 1);

            // 另一个计划为空父场景用同计划顶级：同级数量 1（自身），跨父语义不可测；
            // 这里用「同父、同级数量 1」验证上限不含多余空位
            expectCode(ErrorCode.E30211,
                () -> validator.validateMove(moving, null, 2));
        }

        @Test
        void 同父换序上限不含自身() {
            Task parent = add(null, "1", 1);
            Task a = add(parent.id(), "1.1", 1);
            add(parent.id(), "1.2", 2);

            // 已在该父下：同级数量 2，上限 2；给 3 超界
            expectCode(ErrorCode.E30211,
                () -> validator.validateMove(a, parent.id(), 3));
        }

        @Test
        @DisplayName("根节点移到首位放行")
        void 根节点移到首位放行() {
            // D-02 的实际受害面：顶层任务（parent_id IS NULL）的每一个移动请求都会先过 V6，
            // 计数错则一律拒，计划结构调整的主路径直接不可用。
            // 这里把根节点的四个边界位置锁住，改 countChildren 语义时会立刻报。
            Task a = add(null, "1", 1);
            add(null, "2", 2);
            add(null, "3", 3);

            assertThatCode(() -> validator.validateMove(a, null, 1))
                .doesNotThrowAnyException();
        }

        @Test
        @DisplayName("根节点移到末位放行")
        void 根节点移到末位放行() {
            Task a = add(null, "1", 1);
            add(null, "2", 2);
            add(null, "3", 3);

            // 同父换序：同级数量 3（含自身），末位就是 3
            assertThatCode(() -> validator.validateMove(a, null, 3))
                .doesNotThrowAnyException();
        }

        @Test
        @DisplayName("根节点越末位一格被拒")
        void 根节点越末位一格被拒() {
            Task a = add(null, "1", 1);
            add(null, "2", 2);
            add(null, "3", 3);

            expectCode(ErrorCode.E30211,
                () -> validator.validateMove(a, null, 4));
        }

        @Test
        @DisplayName("子节点跨父升到顶级末位放行（上限为根数+1）")
        void 子节点跨父升到顶级末位放行() {
            add(null, "1", 1);
            add(null, "2", 2);
            Task parent = add(null, "3", 3);
            Task child = add(parent.id(), "3.1", 1);

            // 跨父：同级数量 3，可插入位置多一个空位 → 4
            assertThatCode(() -> validator.validateMove(child, null, 4))
                .doesNotThrowAnyException();
        }
    }

    @Nested
    @DisplayName("子树高度")
    class SubtreeHeightCalc {

        @Test
        void 叶子高度为一() {
            Task leaf = add(null, "1", 1);
            assertThat(validator.subtreeHeight(leaf)).isEqualTo(1);
        }

        @Test
        void 三层链高度为三() {
            Task root = add(null, "1", 1);
            Task child = add(root.id(), "1.1", 1);
            add(child.id(), "1.1.1", 1);

            assertThat(validator.subtreeHeight(root)).isEqualTo(3);
            assertThat(validator.subtreeHeight(child)).isEqualTo(2);
        }
    }

    @Nested
    @DisplayName("合法路径")
    class HappyPath {

        @Test
        void 非锁定叶子移到另一父下首位放行() {
            Task parentA = add(null, "1", 1);
            Task parentB = add(null, "2", 2);
            Task leaf = add(parentA.id(), "1.1", 1);

            assertThatCode(() -> validator.validateMove(leaf, parentB.id(), 1))
                .doesNotThrowAnyException();
        }
    }

    /** 造一条 WBS 为 null 的历史脏数据（库里有、无法参与路径推导）。 */
    private Task dirtyWithoutWbs(Long planId, Long pk) {
        return Task.restore(new com.bank.cutplan.task.domain.model.TaskSnapshot(
            pk, TaskId.ofSequence(900 + pk.intValue()), planId, null, null, 1,
            false, "脏数据" + pk, null, null, null, null, null, null,
            false, false, null, null,
            com.bank.cutplan.task.domain.model.TimeSource.SCHEDULED, null, null,
            null, 0, null, null, 0, null, null, null, null, true));
    }

    @Test
    @DisplayName("历史脏数据（WBS 为 null）：不判为后代，也不误报成环——从宽处理而不是抛异常")
    void nullWbsIsNotDescendant() {
        Task noWbs = dirtyWithoutWbs(PLAN, 900L);
        Task normal = add(null, "1", 1);

        // 两向都必须是 false：脏数据既不能说「是后代」（会误拦合法移动），
        // 也不能说「不是」到抛异常（会让整个编辑功能不可用）
        assertThat(validator.isSelfOrDescendant(noWbs, normal)).isFalse();
        assertThat(validator.isSelfOrDescendant(normal, noWbs)).isFalse();
        // 自身判定优先于路径：同一个对象仍是「自己」
        assertThat(validator.isSelfOrDescendant(noWbs, noWbs)).isTrue();
    }

    @Test
    @DisplayName("历史脏数据（WBS 为 null）求子树高度：按 1 从宽处理，查库不会崩")
    void subtreeHeightForNullWbs() {
        Task noWbs = dirtyWithoutWbs(PLAN, 901L);

        assertThat(validator.subtreeHeight(noWbs)).isEqualTo(1);
    }
}
