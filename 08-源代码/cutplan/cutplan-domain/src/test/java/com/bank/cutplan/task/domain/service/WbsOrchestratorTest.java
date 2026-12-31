package com.bank.cutplan.task.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.ScheduleUpdate;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import com.bank.cutplan.task.domain.repository.WbsUpdate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * WBS 编排器（T-S2-05，I-10）。
 *
 * <p>{@code wbs_code} + {@code sort_no} 的唯一写入口。它的不变量是
 * <b>父子关系与物化路径永远一致</b>——一旦不一致，子树的 LIKE 查询会漏节点、
 * 巡检批量重排会覆盖别人的位置。
 *
 * <p>用例重点：<b>父 code 变了必须向下级联</b>（只改传入的那层，子层编号就全错）、
 * <b>顺序交换不能撞号</b>（先改 sort_no 再统一重算，而不是直接写最终 code）、
 * <b>重排不得碰时间与版本</b>（批量写 WbsUpdate 不递增 version）。
 */
@DisplayName("WbsOrchestrator")
class WbsOrchestratorTest {

    private static final long PLAN = 1L;

    private FakeRepo repo;
    private WbsOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        repo = new FakeRepo();
        orchestrator = new WbsOrchestrator(repo.proxy());
    }

    /** 造一个已落库的任务。 */
    private Task seed(long pk, Long parentPk, String wbs, int sortNo) {
        Task t = Task.create(PLAN, TaskId.ofSequence(pk), "T" + pk, parentPk,
            WbsCode.of(wbs), sortNo);
        t.restoreIdentity(pk, 0);
        repo.byPk.put(pk, t);
        repo.children.computeIfAbsent(parentPk, k -> new ArrayList<>()).add(t);
        return t;
    }

    @Test
    @DisplayName("planId 缺失或父集合为空：直接返回 0，不做任何写")
    void nothingToDo() {
        assertThatThrownBy(() -> orchestrator.reindex(null, Set.of(1L)))
            .isInstanceOf(NullPointerException.class).hasMessageContaining("planId");
        assertThat(orchestrator.reindex(PLAN, null)).isZero();
        assertThat(orchestrator.reindex(PLAN, Set.of())).isZero();
        assertThat(repo.wbsBatches).isEmpty();
    }

    @Test
    @DisplayName("已有编号与顺序全对：返回 0，不产生无意义的批量写")
    void alreadyConsistentIsNoOp() {
        seed(10L, null, "1", 1);
        seed(11L, null, "2", 2);

        assertThat(orchestrator.reindex(PLAN, new HashSet<>(java.util.Arrays.asList((Long) null))))
            .isZero();
        assertThat(repo.wbsBatches).isEmpty();
    }

    @Test
    @DisplayName("顶级节点顺序错了：按当前顺序重写为 1..n")
    void reindexesTopLevelOrder() {
        // 位置 1 上的任务却拿着编号 "2"：典型的手工插队后失配
        seed(1L, null, "2", 1);
        seed(2L, null, "1", 2);

        int changed = orchestrator.reindex(PLAN, new HashSet<>(java.util.Arrays.asList((Long) null)));

        assertThat(changed).isEqualTo(2);
        assertThat(repo.codeOf(1L).value()).isEqualTo("1");
        assertThat(repo.codeOf(2L).value()).isEqualTo("2");
        assertThat(repo.sortOf(1L)).isEqualTo(1);
        assertThat(repo.sortOf(2L)).isEqualTo(2);
    }

    @Test
    @DisplayName("父 code 变了：整棵子树向下级联重排（只改一层会让子层前缀全错）")
    void changedParentCodeCascadesToSubtree() {
        // 父 P 从 "5" 变成 "1"（因为它是第一个顶级节点），子 C 的前缀必须跟着变
        seed(100L, null, "5", 1);
        seed(101L, null, "9", 2);
        seed(200L, 100L, "5.1", 1);
        seed(300L, 200L, "5.1.1", 1);

        orchestrator.reindex(PLAN, new HashSet<>(java.util.Arrays.asList((Long) null)));

        assertThat(repo.codeOf(100L).value()).isEqualTo("1");
        assertThat(repo.codeOf(200L).value()).as("子层前缀跟着父走").isEqualTo("1.1");
        assertThat(repo.codeOf(300L).value()).as("孙层继续级联").isEqualTo("1.1.1");
    }

    @Test
    @DisplayName("批量写在最后一次性落库：中途子层读的是内存真相，不是库里还没更新的旧值")
    void batchWriteHappensOnceAtEnd() {
        seed(100L, null, "5", 1);
        seed(200L, 100L, "5.1", 1);

        orchestrator.reindex(PLAN, new HashSet<>(java.util.Arrays.asList(100L)));

        assertThat(repo.wbsBatches).as("只落一次库").hasSize(1);
        assertThat(repo.rewriteCalls).isZero();
    }

    @Test
    @DisplayName("父节点有无子节点会同步到汇总标记：叶子变汇总、汇总变叶子都靠它")
    void summaryFlagFollowsChildren() {
        seed(100L, null, "1", 1);
        seed(200L, 100L, "1.1", 1);

        orchestrator.reindex(PLAN, new HashSet<>(java.util.Arrays.asList(100L)));

        assertThat(repo.summaryFlags).containsEntry(100L, true);
    }

    @Test
    @DisplayName("没有子节点的父节点被标为非汇总（删空后必须退回叶子，否则它永远不可编辑）")
    void emptyParentIsMarkedLeaf() {
        seed(100L, null, "1", 1);

        orchestrator.reindex(PLAN, new HashSet<>(java.util.Arrays.asList(100L)));

        assertThat(repo.summaryFlags).containsEntry(100L, false);
    }

    @Test
    @DisplayName("向上展开到根：从深层节点调用，祖先层也一起参与重排")
    void expandsSeedsUpToRoots() {
        seed(100L, null, "3", 1);
        seed(200L, 100L, "3.7", 1);
        seed(300L, 200L, "3.7.4", 1);

        orchestrator.reindex(PLAN, new HashSet<>(java.util.Arrays.asList(300L)));

        assertThat(repo.codeOf(100L).value()).as("祖先被重排").isEqualTo("1");
        assertThat(repo.codeOf(200L).value()).isEqualTo("1.1");
        assertThat(repo.codeOf(300L).value()).isEqualTo("1.1.1");
    }

    @Test
    @DisplayName("数据成环时不挂死：靠深度保险退出（脏数据不该让线程卡住）")
    void cyclicParentsDoNotHang() {
        // A.parent = B, B.parent = A
        Task a = seed(1L, 2L, "1.1", 1);
        Task b = seed(2L, 1L, "1", 1);
        repo.byPk.put(1L, a);
        repo.byPk.put(2L, b);

        orchestrator.reindex(PLAN, new HashSet<>(java.util.Arrays.asList(1L)));

        assertThat(repo.wbsBatches).as("不死循环，照常收尾").isNotNull();
    }

    @Test
    @DisplayName("rewriteSubtree：前缀相同或为空时不动库（移动到自己原来的位置不该产生写）")
    void rewriteSubtreeSkipsNoops() {
        assertThat(orchestrator.rewriteSubtree(PLAN, null, WbsCode.of("1"), null)).isZero();
        assertThat(orchestrator.rewriteSubtree(PLAN, WbsCode.of("1"), null, null)).isZero();
        assertThat(orchestrator.rewriteSubtree(PLAN, WbsCode.of("1"), WbsCode.of("1"), null)).isZero();
        assertThat(repo.rewriteCalls).isZero();
    }

    @Test
    @DisplayName("rewriteSubtree：前缀真变了才下发一条 SQL，并把排除节点带上（被移动的节点自己另算）")
    void rewriteSubtreeDelegates() {
        repo.rewritten = 4;

        int rows = orchestrator.rewriteSubtree(PLAN, WbsCode.of("5"), WbsCode.of("1"), 77L);

        assertThat(rows).isEqualTo(4);
        assertThat(repo.rewriteCalls).isEqualTo(1);
        assertThat(repo.lastRewrite).containsExactly(PLAN, "5.", "1.", 77L);
        assertThatThrownBy(() -> orchestrator.rewriteSubtree(null, WbsCode.of("5"), WbsCode.of("1"), null))
            .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("reorder：顺序未变时只做一次 reindex，返回 0")
    void reorderWithSameOrderIsNoop() {
        seed(1L, null, "1", 1);
        seed(2L, null, "2", 2);

        int changed = orchestrator.reorder(PLAN, null, List.of(1L, 2L));

        assertThat(changed).isZero();
    }

    @Test
    @DisplayName("reorder 交换兄弟：先改 sort_no 再统一重算，绝不直接写最终 code（否则与未改名的兄弟撞号）")
    void reorderSwapsWithoutCodeCollision() {
        seed(1L, null, "1", 1);
        seed(2L, null, "2", 2);

        int changed = orchestrator.reorder(PLAN, null, List.of(2L, 1L));

        assertThat(changed).isEqualTo(2);
        assertThat(repo.codeOf(2L).value()).isEqualTo("1");
        assertThat(repo.codeOf(1L).value()).isEqualTo("2");
        assertThat(repo.wbsBatches).as("两步写：先 sort_only，再 reindex").hasSize(2);
        // 第一步只改位置，code 保持原值
        WbsUpdate first = repo.wbsBatches.get(0).get(0);
        assertThat(first.sortNo()).isEqualTo(1);
        assertThat(first.wbsCode().value()).as("第一步不动 code").isEqualTo("2");
    }

    @Test
    @DisplayName("reorder 参数校验：空列表、漏传、多传、重复一律拒绝（漏传会把节点挤到末尾）")
    void reorderValidatesCoverage() {
        seed(1L, null, "1", 1);
        seed(2L, null, "2", 2);

        assertThat(codeOf(() -> orchestrator.reorder(PLAN, null, List.of())))
            .isEqualTo(ErrorCode.E10001);
        assertThat(codeOf(() -> orchestrator.reorder(PLAN, null, List.of(1L))))
            .as("漏传").isEqualTo(ErrorCode.E10001);
        assertThat(codeOf(() -> orchestrator.reorder(PLAN, null, List.of(1L, 2L, 3L))))
            .as("多传").isEqualTo(ErrorCode.E10001);
        assertThat(codeOf(() -> orchestrator.reorder(PLAN, null, List.of(1L, 1L))))
            .as("重复").isEqualTo(ErrorCode.E10001);
        assertThatThrownBy(() -> orchestrator.reorder(null, null, List.of(1L)))
            .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("reorder 子层：重排某个父节点下的子节点，父节点自身编号不变")
    void reorderChildrenKeepsParentCode() {
        seed(100L, null, "1", 1);
        seed(200L, 100L, "1.1", 1);
        seed(300L, 100L, "1.2", 2);

        orchestrator.reorder(PLAN, 100L, List.of(300L, 200L));

        assertThat(repo.codeOf(100L).value()).isEqualTo("1");
        assertThat(repo.codeOf(300L).value()).isEqualTo("1.1");
        assertThat(repo.codeOf(200L).value()).isEqualTo("1.2");
    }

    @Test
    @DisplayName("向上展开遇脏数据超深链：有闸停手，不死循环把请求线程挂住")
    void expandGuardStopsOnOverDeepChain() {
        // 合法域对象造不出 10 层（WbsCode.MAX_DEPTH=8）：这里的父子链本身就是脏数据，
        // 用途只有一个——证明展开循环不会无休止地向上跟 parent_id。
        for (long pk = 1; pk <= 12; pk++) {
            seed(pk, pk + 1, String.valueOf(pk), 1);
        }
        seed(100L, 1L, "1.1", 1);

        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(2),
            () -> orchestrator.reorder(PLAN, 1L, List.of(100L)));
    }

    private static ErrorCode codeOf(Runnable r) {
        try {
            r.run();
            return null;
        } catch (BusinessException e) {
            return e.code();
        }
    }

    // ---------- 替身 ----------

    private static final class FakeRepo {

        final Map<Long, Task> byPk = new LinkedHashMap<>();
        final Map<Long, List<Task>> children = new HashMap<>();
        final List<List<WbsUpdate>> wbsBatches = new ArrayList<>();
        final List<Object[]> rewrites = new ArrayList<>();
        Object[] lastRewrite;
        final Map<Long, Boolean> summaryFlags = new HashMap<>();
        int rewriteCalls;
        int rewritten;

        WbsCode codeOf(long pk) {
            return byPk.get(pk).wbsCode();
        }

        int sortOf(long pk) {
            return byPk.get(pk).sortNo();
        }

        TaskRepository proxy() {
            TaskRepository real = new TaskRepository() {
                @Override
                public Optional<Task> findById(Long taskPk) {
                    return Optional.ofNullable(byPk.get(taskPk));
                }

                @Override
                public Optional<Task> findByTaskId(String taskId) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public boolean existsByTaskId(String taskId) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public List<Task> findByParent(Long planId, Long parentId) {
                    // 真仓储按 sort_no 升序返回；顺序错了重排就无从算起
                    List<Task> list = new ArrayList<>(children.getOrDefault(parentId, List.of()));
                    list.sort(java.util.Comparator.comparingInt(Task::sortNo));
                    return list;
                }

                @Override
                public List<Task> findByPlan(Long planId) {
                    return new ArrayList<>(byPk.values());
                }

                @Override
                public List<Task> findByIds(Collection<Long> taskPks) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public List<Task> findByPlanWindow(Long planId, Instant windowStart,
                                                   Instant windowEnd, int limit, int offset) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public int countByPlanWindow(Long planId, Instant windowStart, Instant windowEnd) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public List<ScheduleDerived> findScheduleDerived(List<Long> taskPks) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public int updateScheduleBatch(List<ScheduleUpdate> updates, long operatorId) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public int updateDerivedBatch(List<DerivedUpdate> updates, long operatorId) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public List<Task> findSubtree(Long planId, String prefix) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public Long save(Task task) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void saveAll(List<Task> tasks) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void updateWbsBatch(List<WbsUpdate> updates) {
                    wbsBatches.add(new ArrayList<>(updates));
                    for (WbsUpdate u : updates) {
                        Task t = byPk.get(u.taskPk());
                        Task moved = Task.restore(new com.bank.cutplan.task.domain.model.TaskSnapshot(
                            t.id(), t.taskId(), t.planId(), t.parentId(), u.wbsCode(), u.sortNo(),
                            t.isSummary(), t.name(), t.stageId(), t.systemId(), t.planTime(),
                            t.duration(), t.durationUnit(), t.calendarId(), t.isMilestone(),
                            t.isTimeLocked(), t.constraintType(), t.constraintDate(),
                            t.timeSource(), t.timeSourceBy(), t.timeSourceAt(), t.status(),
                            t.progress(), t.ownerId(), t.executorIds(), t.version(), t.deletedAt(), null,
                            t.actualStart(), t.actualFinish(), true));
                        byPk.put(u.taskPk(), moved);
                        List<Task> siblings = children.get(moved.parentId());
                        if (siblings != null) {
                            siblings.replaceAll(x -> x.id().equals(u.taskPk()) ? moved : x);
                        }
                    }
                }

                @Override
                public int rewriteSubtreePrefix(Long planId, String oldPrefix, String newPrefix,
                                                Long excludePk) {
                    rewriteCalls++;
                    lastRewrite = new Object[] {planId, oldPrefix, newPrefix, excludePk};
                    rewrites.add(lastRewrite);
                    return rewritten;
                }

                @Override
                public void markSummary(Long taskPk, boolean summary) {
                    summaryFlags.put(taskPk, summary);
                }

                @Override
                public int markDeletedSubtree(Long planId, String wbsPrefix) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public int countChildren(Long planId, Long parentId) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public Set<Long> findParentIdsWithChildren(Long planId) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public Optional<WbsCode> findWbsCode(Long taskPk) {
                    return Optional.ofNullable(byPk.get(taskPk)).map(Task::wbsCode);
                }
            };
            return real;
        }
    }
}
