package com.bank.cutplan.application.task;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.TimeSource;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TaskSnapshot;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 版本冲突上下文单测（T-S3-10，E30220）。
 *
 * <p>这里只钉一件事：**冲突快照不能因为字段缺失而炸**。
 * 409 是给用户的正常分支，一旦在装配快照时 NPE，用户看到的就成了 500，
 * 三列对比弹窗永远弹不出来——而这条路径平时没人走，坏了也发现不了。
 */
class TaskConflictPayloadTest {

    private static final Instant START = Instant.parse("2026-12-20T01:00:00Z");
    private static final Instant FINISH = Instant.parse("2026-12-20T03:00:00Z");

    @Test
    @DisplayName("字段大面积缺失的历史脏数据：快照给 null / 0，不 NPE")
    void snapshotToleratesMissingFields() {
        Task dirty = Task.restore(new TaskSnapshot(901L, null, 100L, null,
            null, 1, false, "脏数据", null, null, null, null, null, null, false,
            false, ConstraintType.ASAP, null, TimeSource.SCHEDULED, null, null, null, 0, null, List.of(), 3, null, null, null, null, true));

        TaskConflictPayload payload = TaskConflictPayload.of(dirty, 2);

        assertThat(payload.baseVersion()).isEqualTo(2);
        // 服务端当前版本必须取聚合上的真实值，不能拿客户端那份凑
        assertThat(payload.currentVersion()).isEqualTo(3);
        assertThat(payload.current().taskPk()).isEqualTo(901L);
        assertThat(payload.current().taskId()).isNull();
        assertThat(payload.current().wbsCode()).isNull();
        assertThat(payload.current().planStart()).isNull();
        assertThat(payload.current().planFinish()).isNull();
        assertThat(payload.current().durationMinutes()).isZero();
    }

    @Test
    @DisplayName("完整任务：可编辑字段逐项搬运，时间取计划区间两端")
    void snapshotCarriesEditableFields() {
        Task task = Task.restore(new TaskSnapshot(902L, TaskId.of("000902"), 100L, null,
            WbsCode.root(1), 1, false, "正常任务", 11L, 22L, TimeRange.of(START, FINISH),
            Duration.of(2, DurationUnit.HOUR), DurationUnit.HOUR, 33L, false, true,
            ConstraintType.ASAP, null, TimeSource.SCHEDULED, null, null, null, 40, 44L, List.of(), 5, null, null, null, null, true));

        TaskConflictPayload payload = TaskConflictPayload.of(task, 5);

        assertThat(payload.current().taskId()).isEqualTo("000902");
        assertThat(payload.current().wbsCode()).isEqualTo("1");
        assertThat(payload.current().planStart()).isEqualTo(START);
        assertThat(payload.current().planFinish()).isEqualTo(FINISH);
        assertThat(payload.current().durationMinutes()).isEqualTo(120L);
        assertThat(payload.current().ownerId()).isEqualTo(44L);
        assertThat(payload.current().stageId()).isEqualTo(11L);
        assertThat(payload.current().systemId()).isEqualTo(22L);
        assertThat(payload.current().timeLocked()).isTrue();
        assertThat(payload.current().progress()).isEqualTo(40);
    }
}
