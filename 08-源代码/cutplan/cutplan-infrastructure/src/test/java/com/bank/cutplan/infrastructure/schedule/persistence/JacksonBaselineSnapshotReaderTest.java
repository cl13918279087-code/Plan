package com.bank.cutplan.infrastructure.schedule.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.infrastructure.support.InfrastructureJson;
import com.bank.cutplan.schedule.domain.model.BaselineSnapshotRow;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 需求 V2.0 · 4.18.1：基线快照反序列化（与写入器对称、坏快照必须报错）。
 *
 * <p>这段读逻辑的静默错形态是「读不到就返回空表」：对比页会把全部任务报成新增，
 * 或者干脆显示零偏差——两种结论都错且无任何提示。
 */
@DisplayName("JacksonBaselineSnapshotReader")
class JacksonBaselineSnapshotReaderTest {

    private static final long PLAN_ID = 7001L;

    private final ObjectMapper mapper = InfrastructureJson.mapper();
    private final JacksonBaselineSnapshotWriter writer =
        new JacksonBaselineSnapshotWriter(mapper);
    private final JacksonBaselineSnapshotReader reader =
        new JacksonBaselineSnapshotReader(mapper);

    private static Task task(long pk, String name, String start, String finish) {
        Task task = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), name, null,
            WbsCode.root((int) pk), (int) pk);
        task.restoreIdentity(pk, 0);
        if (start != null) {
            task.changeTime(TimeRange.of(Instant.parse(start), Instant.parse(finish)),
                ChangeCause.MANUAL, true);
        }
        return task;
    }

    @Test
    @DisplayName("写入再读回：字段与时区口径一致，顺序不变")
    void roundTripKeepsFieldsAndOrder() {
        String snapshot = writer.write(List.of(
            task(1, "甲", "2026-12-20T00:00:00Z", "2026-12-20T04:00:00Z"),
            task(2, "乙", "2026-12-20T04:00:00Z", "2026-12-20T05:00:00Z")));

        List<BaselineSnapshotRow> rows = reader.read(snapshot);

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).taskPk()).isEqualTo(1L);
        assertThat(rows.get(0).name()).isEqualTo("甲");
        assertThat(rows.get(0).planStart()).isEqualTo(Instant.parse("2026-12-20T00:00:00Z"));
        assertThat(rows.get(0).planFinish()).isEqualTo(Instant.parse("2026-12-20T04:00:00Z"));
        assertThat(rows.get(0).durationMinutes()).isEqualTo(240);
        assertThat(rows.get(1).taskPk()).isEqualTo(2L);
    }

    @Test
    @DisplayName("未排期任务（快照里没有时间键）：读成 null，不当成纪元零点")
    void unscheduledReadsNullTimes() {
        List<BaselineSnapshotRow> rows = reader.read(writer.write(List.of(
            task(3, "待排期", null, null))));

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).planStart()).isNull();
        assertThat(rows.get(0).planFinish()).isNull();
    }

    @Test
    @DisplayName("快照为空白或非法 JSON：抛错，不返回空表")
    void blankOrBrokenSnapshotFails() {
        assertThatThrownBy(() -> reader.read(" "))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("快照为空");
        assertThatThrownBy(() -> reader.read("{not json"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("不是合法 JSON");
    }

    @Test
    @DisplayName("结构不对（缺 tasks 数组 / 行缺 taskPk）：抛错，不得把整行当成已删除")
    void brokenStructureFails() {
        assertThatThrownBy(() -> reader.read("{\"items\":[]}"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("缺少 tasks");
        assertThatThrownBy(() -> reader.read("{\"tasks\":[{\"name\":\"甲\"}]}"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("taskPk");
    }
}