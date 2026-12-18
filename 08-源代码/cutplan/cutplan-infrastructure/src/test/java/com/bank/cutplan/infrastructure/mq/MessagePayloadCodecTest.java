package com.bank.cutplan.infrastructure.mq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.infrastructure.support.InfrastructureJson;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 消息正文编解码。
 *
 * <p>Outbox 里存的是字符串，跨进程再读回来。这里编码错一个字，
 * 消费端就是「消息格式不识别」——而且重试一万次也不会好，属于必须一次做对的代码。
 */
@DisplayName("Jackson 消息编解码 / InfrastructureJson")
class MessagePayloadCodecTest {

    private final JacksonMessagePayloadEncoder encoder =
        new JacksonMessagePayloadEncoder(InfrastructureJson.mapper());
    private final JacksonMessagePayloadDecoder decoder = new JacksonMessagePayloadDecoder();

    public record Sample(String taskId, Instant at, Integer version) {
    }

    @Test
    @DisplayName("编码再解码：字段原样回来，时间保持 ISO 文本而不是数字数组")
    void roundTripKeepsIsoTime() {
        Sample sample = new Sample("T-1", Instant.parse("2026-12-18T10:00:00Z"), 3);

        String json = encoder.encode(sample);

        assertThat(json).contains("\"at\":\"2026-12-18T10:00:00Z\"").doesNotContain("[");
        assertThat(decoder.decode(json, Sample.class)).isEqualTo(sample);
    }

    @Test
    @DisplayName("null 内部字段不写进正文（NON_NULL）：消费端老版本不会被新字段炸掉")
    void nullFieldsAreOmitted() {
        String json = encoder.encode(new Sample("T-1", null, null));

        assertThat(json).isEqualTo("{\"taskId\":\"T-1\"}");
    }

    @Test
    @DisplayName("编码 null 事件：正文就是 \"null\"，不抛异常（调用方自己做非空校验）")
    void encodesNullAsLiteral() {
        assertThat(encoder.encode(null)).isEqualTo("null");
    }

    @Test
    @DisplayName("编码失败：抛 IllegalArgumentException 并点名类名（重试无意义，必须当场暴露）")
    void encodeFailureIsIllegalArgument() {
        Object circular = new Object() {
            @SuppressWarnings("unused")
            public Object getSelf() {
                return this;
            }
        };

        assertThatThrownBy(() -> encoder.encode(circular))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("序列化失败");
    }

    @Test
    @DisplayName("解码坏正文：抛 IllegalArgumentException 并带目标类型名（排障时一眼知道反序列化成什么失败）")
    void decodeFailureNamesTargetType() {
        assertThatThrownBy(() -> decoder.decode("{not json", Sample.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Sample");
    }

    @Test
    @DisplayName("解码 Map 泛型载荷：嵌套结构保持类型（数字是 Integer，不是字符串）")
    void decodesNestedMap() {
        String json = "{\"taskPk\":88245,\"tags\":[\"a\",\"b\"],\"nested\":{\"n\":1}}";

        @SuppressWarnings("unchecked")
        Map<String, Object> map = decoder.decode(json, Map.class);

        assertThat(map).containsEntry("taskPk", 88245);
        List<?> tags = (List<?>) map.get("tags");
        assertThat(tags).hasSize(2);
        assertThat(tags.get(0)).isEqualTo("a");
        assertThat(tags.get(1)).isEqualTo("b");
        assertThat(map.get("nested")).isInstanceOf(Map.class);
    }

    @Test
    @DisplayName("mapper 是单例且线程安全：两次取到同一实例（每处 new 一个会拖慢首次序列化）")
    void mapperIsSharedSingleton() {
        assertThat(InfrastructureJson.mapper()).isSameAs(InfrastructureJson.mapper());
        assertThat(InfrastructureJson.mapper()).isInstanceOf(ObjectMapper.class);
    }

    @Test
    @DisplayName("Map 里的 null 值被丢弃（NON_NULL 对 Map 也生效）：消费端拿到的是「字段缺失」而不是「字段为 null」")
    void mapNullValuesAreDropped() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("a", null);
        m.put("b", 1);

        assertThat(encoder.encode(m)).as("这是个坑：消费端要按「可能缺字段」写，不能假设 key 一定存在")
            .isEqualTo("{\"b\":1}");
    }
}