package com.bank.cutplan.infrastructure.schedule.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.infrastructure.support.InfrastructureJson;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 基线快照的 Jackson 实现（T-S4-06）。
 *
 * <p>快照是<b>历史凭证</b>，不是任务备份。用例第一件盯的就是字段集：
 * 只许有对比要用的那 9 个字段，谁往里加 `executorIds`、`ownerId`，
 * 就会有人把基线当「任务备份表」用，而两者保留策略完全相反
 * （基线段不可变、备份可丢弃）。
 */
@DisplayName("JacksonBaselineSnapshotWriter")
class JacksonBaselineSnapshotWriterTest {

    private static final long PLAN_ID = 7001L;

    private final ObjectMapper mapper = InfrastructureJson.mapper();
    private final JacksonBaselineSnapshotWriter writer =
        new JacksonBaselineSnapshotWriter(mapper);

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
    @DisplayName("只写对比要用的字段：9 个，不多不少（多了就会被当任务备份表用）")
    void writesExactlyTheComparableFields() throws Exception {
        JsonNode root = mapper.readTree(writer.write(List.of(
            task(1, "割接窗口", "2026-12-20T00:00:00Z", "2026-12-20T04:00:00Z"))));

        JsonNode item = root.get("tasks").get(0);
        List<String> fields = new ArrayList<>();
        item.fieldNames().forEachRemaining(fields::add);

        assertThat(fields).containsExactly(
            "taskPk", "wbsCode", "name", "planStart", "planFinish",
            "durationMinutes", "progress", "timeLocked", "version");
        assertThat(fields)
            .as("planId/parentId/executorIds 这类字段不进快照")
            .doesNotContain("planId", "parentId", "executorIds", "ownerId", "status");
    }

    @Test
    @DisplayName("字段值取自聚合：主键、WBS、名称、计划起止、工期分钟、进度、时间锁定、版本")
    void fieldValuesComeFromAggregate() throws Exception {
        Task t = task(12, "数据迁移", "2026-12-20T00:00:00Z", "2026-12-20T04:00:00Z");
        t.lockTime(true);

        JsonNode item = mapper.readTree(writer.write(List.of(t))).get("tasks").get(0);

        assertThat(item.get("taskPk").asLong()).isEqualTo(12L);
        assertThat(item.get("name").asText()).isEqualTo("数据迁移");
        assertThat(item.get("wbsCode").asText()).isEqualTo(t.wbsCode().value());
        assertThat(item.get("durationMinutes").asInt()).isEqualTo(240);
        assertThat(item.get("progress").asInt()).isZero();
        assertThat(item.get("timeLocked").asBoolean()).isTrue();
        assertThat(item.get("version").asInt()).isZero();
        assertThat(item.get("planStart").asText()).isEqualTo("2026-12-20T00:00:00Z");
        assertThat(item.get("planFinish").asText()).isEqualTo("2026-12-20T04:00:00Z");
    }

    @Test
    @DisplayName("未排期任务（没有计划时间）：起止字段整体省略，不抛、不写成今天")
    void unscheduledTaskWritesNullTimes() throws Exception {
        // 共享 mapper 配了 NON_NULL：null 字段不输出，快照里就是「没有这个键」。
        // 对比时「键缺失」与「值为 null」按同一语义处理（都是没时间）
        JsonNode item = mapper.readTree(
            writer.write(List.of(task(3, "待排期", null, null)))).get("tasks").get(0);

        assertThat(item.hasNonNull("planStart")).isFalse();
        assertThat(item.hasNonNull("planFinish")).isFalse();
        assertThat(item.get("durationMinutes").asInt()).isZero();
        assertThat(item.get("taskPk").asLong()).isEqualTo(3L);
    }

    @Test
    @DisplayName("空任务集：写出 {\"tasks\":[]}，不是 null")
    void emptyListWritesEmptyArray() throws Exception {
        JsonNode root = mapper.readTree(writer.write(List.of()));

        assertThat(root.get("tasks").isArray()).isTrue();
        assertThat(root.get("tasks")).isEmpty();
    }

    @Test
    @DisplayName("顺序按传入顺序（基线对比按 WBS 顺序逐行比，乱序会误报一堆差异）")
    void keepsInputOrder() throws Exception {
        JsonNode items = mapper.readTree(writer.write(List.of(
            task(1, "甲", "2026-12-20T00:00:00Z", "2026-12-20T01:00:00Z"),
            task(2, "乙", "2026-12-20T01:00:00Z", "2026-12-20T02:00:00Z"),
            task(3, "丙", "2026-12-20T02:00:00Z", "2026-12-20T03:00:00Z"))))
            .get("tasks");

        assertThat(items).hasSize(3);
        assertThat(items.get(0).get("name").asText()).isEqualTo("甲");
        assertThat(items.get(1).get("name").asText()).isEqualTo("乙");
        assertThat(items.get(2).get("name").asText()).isEqualTo("丙");
    }

    @Test
    @DisplayName("时间按 ISO 文本存：库里可读、跨版本可解析，不用数字时间戳")
    void timesAreIsoText() {
        String json = writer.write(List.of(
            task(1, "甲", "2026-12-20T00:00:00Z", "2026-12-20T04:00:00Z")));

        assertThat(json).contains("\"planStart\":\"2026-12-20T00:00:00Z\"");
    }

    @Test
    @DisplayName("序列化失败（字段混进不可序列化对象）：抛 IllegalStateException，不写半份快照")
    void serializationFailureIsLoud() {
        ObjectMapper broken = new ObjectMapper() {
            @Override
            public String writeValueAsString(Object value) throws JsonProcessingException {
                throw new JsonProcessingException("boom") { };
            }
        };
        JacksonBaselineSnapshotWriter failing = new JacksonBaselineSnapshotWriter(broken);

        assertThatThrownBy(() -> failing.write(List.of(
            task(1, "甲", "2026-12-20T00:00:00Z", "2026-12-20T04:00:00Z"))))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("基线快照序列化失败");
    }
}
