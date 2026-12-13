package com.bank.cutplan.task.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * WbsOrchestrator 单测（T-S1-05）。
 *
 * <p>验收口径来自实施清单：重排后 wbs 无重复无空洞、跨父移动前缀整体重写、
 * 且结构维护**不得**产生任何时间事件（拖位置不重排）。
 */
class WbsOrchestratorTest {

    private static final Long PLAN = 1L;

    private InMemoryTaskRepository repo;
    private WbsOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        repo = new InMemoryTaskRepository();
        orchestrator = new WbsOrchestrator(repo);
    }

    private Task add(Long parentPk, String wbs, int sortNo) {
        Task t = Task.create(PLAN, TaskId.ofSequence(repo.findByPlan(PLAN).size() + 1),
            "任务" + wbs, parentPk, WbsCode.of(wbs), sortNo);
        repo.save(t);
        return t;
    }

    private static Set<Long> parents(Long... pks) {
        Set<Long> s = new LinkedHashSet<>();
        Collections.addAll(s, pks);
        return s;
    }

    @Nested
    @DisplayName("同级重排")
    class ReindexSameLevel {

        @Test
        void 顶级序号重排为一到三且路径连续() {
            Task a = add(null, "3", 3);
            Task b = add(null, "5", 5);
            Task c = add(null, "9", 9);

            int changed = orchestrator.reindex(PLAN, parents((Long) null));

            assertThat(changed).isEqualTo(3);
            assertThat(repo.findById(a.id()).orElseThrow().wbsCode().value()).isEqualTo("1");
            assertThat(repo.findById(b.id()).orElseThrow().wbsCode().value()).isEqualTo("2");
            assertThat(repo.findById(c.id()).orElseThrow().wbsCode().value()).isEqualTo("3");
            assertThat(repo.findById(a.id()).orElseThrow().sortNo()).isEqualTo(1);
            assertThat(repo.findById(c.id()).orElseThrow().sortNo()).isEqualTo(3);
        }

        @Test
        void 子层重排时带上父前缀() {
            Task parent = add(null, "1", 1);
            Task x = add(parent.id(), "1.2", 2);
            Task y = add(parent.id(), "1.4", 4);

            orchestrator.reindex(PLAN, parents(parent.id()));

            assertThat(repo.findById(x.id()).orElseThrow().wbsCode().value()).isEqualTo("1.1");
            assertThat(repo.findById(y.id()).orElseThrow().wbsCode().value()).isEqualTo("1.2");
        }

        @Test
        void 已在正确位置时返回零且不产生无谓更新() {
            add(null, "1", 1);
            add(null, "2", 2);

            assertThat(orchestrator.reindex(PLAN, parents((Long) null))).isZero();
        }

        @Test
        void 空集合直接返回零() {
            add(null, "1", 1);
            assertThat(orchestrator.reindex(PLAN, Collections.emptySet())).isZero();
        }
    }

    @Nested
    @DisplayName("父子联动")
    class Cascade {

        @Test
        void 父节点位置变化后子节点前缀随之重写() {
            Task a = add(null, "13", 3);
            Task b = add(null, "11", 5);
            Task c = add(null, "12", 8);
            Task aChild = add(a.id(), "13.1", 1);
            Task bChild = add(b.id(), "11.1", 1);

            orchestrator.reindex(PLAN, parents((Long) null));

            // 重排后按 sort_no 升序：a(3)→1、b(5)→2、c(8)→3；子节点前缀必须跟着换
            assertThat(repo.findById(a.id()).orElseThrow().wbsCode().value()).isEqualTo("1");
            assertThat(repo.findById(aChild.id()).orElseThrow().wbsCode().value()).isEqualTo("1.1");
            assertThat(repo.findById(b.id()).orElseThrow().wbsCode().value()).isEqualTo("2");
            assertThat(repo.findById(bChild.id()).orElseThrow().wbsCode().value()).isEqualTo("2.1");
        }

        @Test
        void 重排同步汇总标记() {
            Task parent = add(null, "1", 1);
            Task child = add(parent.id(), "1.1", 1);

            orchestrator.reindex(PLAN, parents(parent.id(), (Long) null));

            assertThat(repo.findById(parent.id()).orElseThrow().isSummary()).isTrue();
            assertThat(repo.findById(child.id()).orElseThrow().isSummary()).isFalse();
        }

        @Test
        void 重排不产生任何领域事件() {
            Task parent = add(null, "1", 1);
            add(parent.id(), "1.1", 1);
            parent.pullEvents();

            orchestrator.reindex(PLAN, parents(parent.id()));

            assertThat(repo.findById(parent.id()).orElseThrow().peekEvents()).isEmpty();
        }
    }

    @Nested
    @DisplayName("子树前缀重写")
    class SubtreeRewrite {

        @Test
        void 整棵子树换前缀且不含被移动节点自身() {
            Task moved = add(null, "1", 1);
            Task child = add(moved.id(), "1.1", 1);
            Task grandChild = add(child.id(), "1.1.1", 1);

            orchestrator.rewriteSubtree(PLAN, WbsCode.of("1"), WbsCode.of("3"), moved.id());

            assertThat(repo.findById(moved.id()).orElseThrow().wbsCode().value()).isEqualTo("1");
            assertThat(repo.findById(child.id()).orElseThrow().wbsCode().value()).isEqualTo("3.1");
            assertThat(repo.findById(grandChild.id()).orElseThrow().wbsCode().value())
                .isEqualTo("3.1.1");
        }

        @Test
        void 新旧前缀相同时不动数据() {
            Task child = add(null, "1.1", 1);

            orchestrator.rewriteSubtree(PLAN, WbsCode.of("1.1"), WbsCode.of("1.1"), null);

            assertThat(repo.findById(child.id()).orElseThrow().wbsCode().value()).isEqualTo("1.1");
        }

        @Test
        void 前缀为空时安全返回() {
            Task child = add(null, "1", 1);

            orchestrator.rewriteSubtree(PLAN, null, WbsCode.of("2"), null);

            assertThat(repo.findById(child.id()).orElseThrow().wbsCode().value()).isEqualTo("1");
        }
    }

    @Nested
    @DisplayName("大集合同级重排")
    class Bulk {

        @Test
        void 一千个同级节点重排后路径唯一且连续() {
            for (int i = 1; i <= 1000; i++) {
                add(null, String.valueOf(2000 - i), 2000 - i);
            }

            orchestrator.reindex(PLAN, parents((Long) null));

            List<Task> after = repo.findByParent(PLAN, null);
            assertThat(after).hasSize(1000);
            for (int i = 0; i < 1000; i++) {
                assertThat(after.get(i).sortNo()).isEqualTo(i + 1);
                assertThat(after.get(i).wbsCode().value()).isEqualTo(String.valueOf(i + 1));
            }
        }
    }

    @Nested
    @DisplayName("成环历史数据兜底")
    class CycleGuard {

        @Test
        void 父链成环时不死循环() {
            Task a = add(null, "1", 1);
            Task b = add(a.id(), "1.1", 1);
            // 人为制造 parent_id 成环：a 的父指向 b（仅内存对象，绕过校验）
            a.moveTo(b.id(), a.planId(), WbsCode.of("1"), 1);

            int changed = orchestrator.reindex(PLAN, parents(a.id()));

            assertThat(changed).isGreaterThanOrEqualTo(0);
            assertThat(repo.findById(b.id())).isPresent();
        }
    }
}
