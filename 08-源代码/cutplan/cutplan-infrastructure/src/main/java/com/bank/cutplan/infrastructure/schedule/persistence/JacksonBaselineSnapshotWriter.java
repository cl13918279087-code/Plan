package com.bank.cutplan.infrastructure.schedule.persistence;

import com.bank.cutplan.schedule.domain.repository.BaselineSnapshotWriter;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 基线快照的 Jackson 实现（T-S4-06）。
 *
 * <p>快照只存对比需要的字段，不存整条任务：基线是历史凭证，字段一多就会有人
 * 把它当「任务备份表」用，而备份与基线的保留策略完全不同（基线段不可变、备份可丢弃）。
 */
@Component
public class JacksonBaselineSnapshotWriter implements BaselineSnapshotWriter {

    private final ObjectMapper objectMapper;

    public JacksonBaselineSnapshotWriter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String write(List<Task> tasks) {
        List<Map<String, Object>> items = new ArrayList<>(tasks.size());
        for (Task task : tasks) {
            Map<String, Object> item = new LinkedHashMap<>();
            // 未排期任务没有计划时间（导入新建但还没排的那批）：照实写 null，
            // 不能 NPE——否则一个未排期任务就让整条基线段创建失败
            TimeRange planTime = task.planTime();
            item.put("taskPk", task.id());
            item.put("wbsCode", task.wbsCode().value());
            item.put("name", task.name());
            item.put("planStart", planTime == null ? null : planTime.start());
            item.put("planFinish", planTime == null ? null : planTime.finish());
            item.put("durationMinutes", task.duration().minutes());
            item.put("progress", task.progress());
            item.put("timeLocked", task.isTimeLocked());
            item.put("version", task.version());
            items.add(item);
        }
        try {
            return objectMapper.writeValueAsString(Map.of("tasks", items));
        } catch (JsonProcessingException e) {
            // 快照序列化失败是编程错误（字段里混进不可序列化对象），直接抛不吞
            throw new IllegalStateException("基线快照序列化失败", e);
        }
    }
}
