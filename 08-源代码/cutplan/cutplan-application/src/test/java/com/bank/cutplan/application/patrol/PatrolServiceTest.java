package com.bank.cutplan.application.patrol;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.messaging.domain.model.OutboxMessage;
import com.bank.cutplan.messaging.domain.repository.MessageTable;
import com.bank.cutplan.patrol.domain.model.PatrolFindingType;
import com.bank.cutplan.patrol.domain.model.PatrolReport;
import com.bank.cutplan.patrol.domain.model.PlanTaskStructure;
import com.bank.cutplan.patrol.domain.repository.PatrolRepository;
import com.bank.cutplan.patrol.domain.service.WbsConsistencyChecker;
import com.bank.cutplan.task.domain.repository.TaskIdSequenceRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 日巡检编排（T-S4-08）。 */
class PatrolServiceTest {

    private static final long PLAN = 7L;

    @Test
    @DisplayName("全部健康时报告为空且统计正确")
    void reportsHealthy() {
        PatrolReport report = service(List.of(structure(1L, "000001", null, "1", 1, 1)), 0, 1)
            .inspect();

        assertThat(report.healthy()).isTrue();
        assertThat(report.planCount()).isEqualTo(1);
        assertThat(report.taskCount()).isEqualTo(1);
        assertThat(report.checkedAt()).isNotNull();
    }

    @Test
    @DisplayName("WBS 偏移被报出，并按计划归组统计")
    void reportsWbsDriftPerPlan() {
        PatrolReport report = service(List.of(
            structure(1L, "000001", null, "1", 1, 1),
            structure(2L, "000002", 1L, "1.5", 1, 2)), 0, 1).inspect();

        assertThat(report.healthy()).isFalse();
        assertThat(report.count(PatrolFindingType.WBS_DRIFT)).isEqualTo(1);
        assertThat(report.findings().get(0).planId()).isEqualTo(PLAN);
    }

    @Test
    @DisplayName("重复编号被报出")
    void reportsDuplicateTaskId() {
        PatrolReport report = service(List.of(structure(1L, "000001", null, "1", 1, 1)),
            0, 1, List.of("000001")).inspect();

        assertThat(report.count(PatrolFindingType.TASK_ID_DUPLICATE)).isEqualTo(1);
    }

    @Test
    @DisplayName("出箱积压超阈值才告警：等于阈值不报")
    void reportsOutboxBacklogOnlyAboveLimit() {
        assertThat(service(List.of(), 1_000, 1).inspect().healthy()).isTrue();

        PatrolReport over = service(List.of(), 1_001, 1).inspect();
        assertThat(over.count(PatrolFindingType.OUTBOX_BACKLOG)).isEqualTo(1);
        assertThat(over.findings().get(0).detail()).contains("1001");
    }

    @Test
    @DisplayName("编号序列贴近上限时告警")
    void reportsSequenceExhaustion() {
        PatrolReport report = service(List.of(), 0, 900_000).inspect();

        assertThat(report.count(PatrolFindingType.SEQUENCE_EXHAUSTION)).isEqualTo(1);
    }

    @Test
    @DisplayName("一项检查报问题不影响其余检查继续执行")
    void keepsCheckingAfterOneProblem() {
        PatrolReport report = service(List.of(structure(2L, "000002", 999L, "9.1", 1, 2)),
            5_000, 900_001, List.of("000002", "000003")).inspect();

        assertThat(report.count(PatrolFindingType.WBS_DRIFT)).isEqualTo(1);
        assertThat(report.count(PatrolFindingType.OUTBOX_BACKLOG)).isEqualTo(1);
        assertThat(report.count(PatrolFindingType.SEQUENCE_EXHAUSTION)).isEqualTo(1);
        assertThat(report.count(PatrolFindingType.TASK_ID_DUPLICATE)).isEqualTo(2);
    }

    private PatrolService service(List<PlanTaskStructure> structures, long pending, long sequence,
                                  List<String> duplicates) {
        PatrolRepository repository = new FakePatrolRepository(structures, duplicates);
        MessageTable table = new FakeMessageTable(pending);
        return new PatrolService(repository, table, new FakeSequence(sequence),
            new WbsConsistencyChecker(), PatrolSettings.defaults());
    }

    private PatrolService service(List<PlanTaskStructure> structures, long pending, long sequence) {
        return service(structures, pending, sequence, List.of());
    }

    private PlanTaskStructure structure(Long pk, String taskId, Long parentPk, String wbs,
                                        int sortNo, int level) {
        return new PlanTaskStructure(PLAN, pk, taskId, parentPk, wbs, sortNo, level);
    }

    private static final class FakePatrolRepository implements PatrolRepository {

        private final List<PlanTaskStructure> structures;
        private final List<String> duplicates;

        private FakePatrolRepository(List<PlanTaskStructure> structures, List<String> duplicates) {
            this.structures = structures;
            this.duplicates = duplicates;
        }

        @Override
        public List<PlanTaskStructure> loadAllStructures() {
            return new ArrayList<>(structures);
        }

        @Override
        public List<String> findDuplicatedTaskIds() {
            return duplicates;
        }
    }

    private static final class FakeMessageTable implements MessageTable {

        private final long pending;

        private FakeMessageTable(long pending) {
            this.pending = pending;
        }

        @Override
        public long enqueue(String topic, String payload) {
            throw new UnsupportedOperationException("巡检不写消息");
        }

        @Override
        public List<OutboxMessage> claimPending(Instant now, int limit) {
            return List.of();
        }

        @Override
        public int markSent(long id) {
            return 0;
        }

        @Override
        public int reschedule(long id, int retryCount, Instant nextRetryAt) {
            return 0;
        }

        @Override
        public int markFailed(long id, int retryCount) {
            return 0;
        }

        @Override
        public long countPending(Instant now) {
            return pending;
        }
    }

    private static final class FakeSequence implements TaskIdSequenceRepository {

        private long current;

        private FakeSequence(long current) {
            this.current = current;
        }

        @Override
        public long nextValue() {
            return ++current;
        }

        @Override
        public long currentValue() {
            return current;
        }

        @Override
        public void advanceTo(long value) {
            current = Math.max(current, value);
        }

        @Override
        public void resetTo(long value) {
            current = value;
        }
    }
}