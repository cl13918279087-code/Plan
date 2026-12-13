package com.bank.cutplan.infrastructure.support;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/**
 * 基础设施层共用的 JSON 编解码器。
 *
 * <p>两处关键配置：
 * <ul>
 *   <li>注册 {@link JavaTimeModule} —— 不注册的话 {@code Instant}/{@code LocalTime}
 *       会被当成普通对象序列化成字段数组，存进 jsonb 后人根本看不懂</li>
 *   <li>关闭 {@code WRITE_DATES_AS_TIMESTAMPS} —— 时间写成 ISO 文本而不是数字，
 *       排程相关的 jsonb 字段（工作时段、变更预览）要能被人在库里直接读懂</li>
 * </ul>
 */
public final class InfrastructureJson {

    private static final ObjectMapper MAPPER = create();

    private InfrastructureJson() {
    }

    private static ObjectMapper create() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mapper.setSerializationInclusion(JsonInclude.Include.NON_NULL);
        return mapper;
    }

    /** 共用的编解码器。线程安全，可直接复用。 */
    public static ObjectMapper mapper() {
        return MAPPER;
    }
}
