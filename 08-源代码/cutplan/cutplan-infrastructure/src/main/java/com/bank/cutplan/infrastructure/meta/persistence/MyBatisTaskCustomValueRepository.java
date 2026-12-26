package com.bank.cutplan.infrastructure.meta.persistence;

import com.bank.cutplan.infrastructure.support.InfrastructureJson;
import com.bank.cutplan.meta.domain.repository.TaskCustomValueRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 任务自定义字段取值的 MyBatis 实现（S-18c2）。
 *
 * <p>JSON 编解码用 {@link InfrastructureJson}（已关 {@code WRITE_DATES_AS_TIMESTAMPS}）：
 * DATE 列写成 {@code "2026-12-27"} 而不是数组 {@code [2026,12,27]}，
 * 否则库里的值人读不懂，公式聚合拿到的也不是同一个口径。
 *
 * <p>读取遇到空行/空对象一律返回空表：调用方不该在「没录过」和「全清空了」之间做分支。
 */
@Component
public class MyBatisTaskCustomValueRepository implements TaskCustomValueRepository {

    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE =
        new TypeReference<>() {
        };

    private final TaskCustomValueMapper mapper;

    public MyBatisTaskCustomValueRepository(TaskCustomValueMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Map<String, Object> findByTask(long taskPk) {
        String text = mapper.findValuesText(taskPk);
        if (text == null || text.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = InfrastructureJson.mapper().readValue(text, MAP_TYPE);
            return parsed == null ? new LinkedHashMap<>() : parsed;
        } catch (JsonProcessingException e) {
            // 库里是 jsonb，PG 已保证语法合法；解析失败只可能是列被手工改成了非对象（如 "[]"）
            throw new IllegalStateException("task_custom_value.values 不是 JSON 对象：taskPk=" + taskPk, e);
        }
    }

    @Override
    public void save(long taskPk, long planId, Map<String, Object> values) {
        Map<String, Object> safe = values == null ? Map.of() : values;
        try {
            mapper.upsert(taskPk, planId, InfrastructureJson.mapper().writeValueAsString(safe));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("task_custom_value.values 序列化失败：taskPk=" + taskPk, e);
        }
    }
}