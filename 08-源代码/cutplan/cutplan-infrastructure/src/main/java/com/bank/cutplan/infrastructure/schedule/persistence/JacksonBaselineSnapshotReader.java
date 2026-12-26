package com.bank.cutplan.infrastructure.schedule.persistence;

import com.bank.cutplan.schedule.domain.model.BaselineSnapshotRow;
import com.bank.cutplan.schedule.domain.repository.BaselineSnapshotReader;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 基线快照的 Jackson 读取实现（需求 V2.0 · 4.18.1）。
 *
 * <p>与 {@link JacksonBaselineSnapshotWriter} 严格对称：写入器写 JSON 对象时间
 * （默认 {@code Instant} 序列化为 ISO-8601），读取器同样按 ISO-8601 解析。
 * 两侧口径若不同步，对比会整体偏移时区而不报错——所以这里只认 ISO-8601，
 * 解析失败直接抛，不做「猜格式」兜底。
 *
 * <p>快照正文为空、非对象或缺 {@code tasks} 数组一律抛错，不返回空表：
 * 空表会让对比页把全部任务报成「新增」，比报错更难查。
 */
@Component
public class JacksonBaselineSnapshotReader implements BaselineSnapshotReader {

    private final ObjectMapper objectMapper;

    public JacksonBaselineSnapshotReader(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public List<BaselineSnapshotRow> read(String snapshot) {
        if (snapshot == null || snapshot.isBlank()) {
            throw new IllegalStateException("基线快照为空，无法对比");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(snapshot);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("基线快照不是合法 JSON，无法对比", e);
        }
        JsonNode tasks = root == null ? null : root.get("tasks");
        if (tasks == null || !tasks.isArray()) {
            throw new IllegalStateException("基线快照缺少 tasks 数组，无法对比");
        }
        List<BaselineSnapshotRow> rows = new ArrayList<>(tasks.size());
        for (JsonNode item : tasks) {
            rows.add(new BaselineSnapshotRow(
                longValue(item, "taskPk"),
                textValue(item, "wbsCode"),
                textValue(item, "name"),
                instantValue(item, "planStart"),
                instantValue(item, "planFinish"),
                item.path("durationMinutes").asInt(0)));
        }
        return rows;
    }

    private static Long longValue(JsonNode item, String field) {
        JsonNode node = item.get(field);
        if (node == null || node.isNull()) {
            // taskPk 是行身份，缺了就无法与当前计划对齐，不能默认 0（0 号任务不存在，
            // 会把整行静默归为「已删除」）
            throw new IllegalStateException("基线快照缺少 " + field + "，无法对比");
        }
        return node.asLong();
    }

    private static String textValue(JsonNode item, String field) {
        JsonNode node = item.get(field);
        return node == null || node.isNull() ? null : node.asText();
    }

    private static Instant instantValue(JsonNode item, String field) {
        JsonNode node = item.get(field);
        if (node == null || node.isNull()) {
            // 未排期任务照实返回 null（与写入器口径一致），不是错误
            return null;
        }
        return Instant.parse(node.asText());
    }
}