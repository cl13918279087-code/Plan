package com.bank.cutplan.application.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.schedule.domain.model.Baseline;
import com.bank.cutplan.schedule.domain.model.BaselineDiff;
import com.bank.cutplan.schedule.domain.model.BaselineDiff.Kind;
import com.bank.cutplan.schedule.domain.model.BaselineSnapshotRow;
import com.bank.cutplan.schedule.domain.repository.BaselineRepository;
import com.bank.cutplan.schedule.domain.service.BaselineDiffCalculator;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryDependencyRepository;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 需求 V2.0 · 4.18.1~4.18.2：基线对比服务（选基线的口径与无基线的报错）。
 *
 * <p>最要命的静默错是「没基线时返回一份零偏差」：用户会以为计划没变，
 * 而事实是从来没有承诺过基线。
 */
class BaselineDiffServiceTest {

    private static final long PLAN_ID = 2048L;
    private static final Instant BASE = Instant.parse("2026-12-20T00:00:00Z");

    private FakeBaselineRepository baselineRepo;
    private InMemoryTaskRepository taskRepo;
    private InMemoryDependencyRepository depRepo;
    /** 替身读取器：按快照正文返回固定行，便于钉「读的是哪条基线的快照」。 */
    private final List<String> readCalls = new ArrayList<>();
    private BaselineDiffService service;

    @BeforeEach
    void setUp() {
        baselineRepo = new FakeBaselineRepository();
        taskRepo = new InMemoryTaskRepository();
        depRepo = new InMemoryDependencyRepository();
        readCalls.clear();
        service = new BaselineDiffService(baselineRepo, snapshot -> {
            readCalls.add(snapshot);
            return List.of(new BaselineSnapshotRow(1L, "1", "任务A", BASE,
                BASE.plusSeconds(3600), 60));
        }, taskRepo, depRepo, new BaselineDiffCalculator());
    }

    private static Task task(long pk, int startMin, int finishMin) {
        Task t = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), "任务A", null,
            WbsCode.root(1), 1);
        t.restoreIdentity(pk, 0);
        t.changeTime(TimeRange.of(BASE.plusSeconds(startMin * 60L),
            BASE.plusSeconds(finishMin * 60L)), ChangeCause.MANUAL, true);
        return t;
    }

    private static Baseline baseline(long id, int no, String snapshot, boolean revoked) {
        Baseline b = Baseline.publish(PLAN_ID, no, snapshot, 1, 1001L,
            Instant.parse("2026-12-19T00:00:00Z")).withId(id);
        return revoked ? b.revoke(1001L, Instant.parse("2026-12-19T12:00:00Z"), "换基线") : b;
    }

    @Test
    @DisplayName("不指定基线：用当前生效的那条，偏差按快照算")
    void usesActiveBaselineByDefault() {
        baselineRepo.store.add(baseline(11L, 1, "old-active", true));
        baselineRepo.store.add(baseline(12L, 2, "current-active", false));
        taskRepo.save(task(1L, 30, 90));

        BaselineDiff diff = service.compare(PLAN_ID, null);

        assertThat(diff.baselineId()).isEqualTo(12L);
        assertThat(diff.baselineNo()).isEqualTo(2);
        assertThat(readCalls).containsExactly("current-active");
        assertThat(diff.tasks().get(0).kind()).isEqualTo(Kind.COMPARABLE);
        assertThat(diff.tasks().get(0).deviation().finishMinutes()).isEqualTo(30);
    }

    @Test
    @DisplayName("没有生效基线：报 E30222，不返回零偏差、不读快照")
    void noActiveBaselineFails() {
        assertThatThrownBy(() -> service.compare(PLAN_ID, null))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30222);
        assertThat(readCalls).isEmpty();
    }

    @Test
    @DisplayName("指定已撤销的历史基线：比那一条，而不是偷偷换成生效基线")
    void explicitBaselinePicksHistoricalOne() {
        baselineRepo.store.add(baseline(11L, 1, "old-revoked", true));
        baselineRepo.store.add(baseline(12L, 2, "current-active", false));
        taskRepo.save(task(1L, 0, 60));

        BaselineDiff diff = service.compare(PLAN_ID, 11L);

        assertThat(diff.baselineId()).isEqualTo(11L);
        assertThat(diff.baselineNo()).isEqualTo(1);
        assertThat(readCalls).containsExactly("old-revoked");
        assertThat(diff.summary().affectedCount()).isZero();
    }

    @Test
    @DisplayName("指定不存在的基线（含别的计划的基线）：报 E30222，不静默换一条")
    void unknownBaselineFails() {
        baselineRepo.store.add(baseline(12L, 2, "current-active", false));

        assertThatThrownBy(() -> service.compare(PLAN_ID, 99L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30222);
        assertThat(readCalls).isEmpty();
    }

    /** 内存替身：只放用得到的四个方法语义。 */
    private static final class FakeBaselineRepository implements BaselineRepository {

        private final List<Baseline> store = new ArrayList<>();

        @Override
        public Optional<Baseline> findActive(long planId) {
            return store.stream().filter(Baseline::isActive).findFirst();
        }

        @Override
        public int nextBaselineNo(long planId) {
            return store.size() + 1;
        }

        @Override
        public Baseline insert(Baseline baseline) {
            store.add(baseline);
            return baseline;
        }

        @Override
        public int revoke(long baselineId, long operatorId, Instant at, String reason) {
            return 0;
        }

        @Override
        public List<Baseline> listByPlan(long planId) {
            return new ArrayList<>(store);
        }
    }
}
