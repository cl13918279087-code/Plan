package com.bank.cutplan.infrastructure.meta.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.meta.domain.model.CustomFieldValidation;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code validation} jsonb 编解码（S-18b）。
 *
 * <p>库里的 jsonb 可能来自本仓储写入，也可能来自迁移脚本/手工修数，
 * 所以「缺键、未知键、字面量 null、不是对象」四种都要有确定行为，不能靠真库 IT 顺手覆盖。
 */
class CustomFieldValidationJsonTest {

    /** 被测编解码器的短别名（同包可见的静态嵌套类）。 */
    private static final class Json {
        static String toJson(CustomFieldValidation v) {
            return MyBatisCustomFieldRepository.ValidationJson.toJson(v);
        }

        static CustomFieldValidation fromJson(String json, boolean required) {
            return MyBatisCustomFieldRepository.ValidationJson.fromJson(json, required);
        }
    }

    @Test
    @DisplayName("全部约束写入后原样读回，JSON 含 4.19.3 点名的键")
    void roundTripKeepsAllConstraints() {
        CustomFieldValidation source = new CustomFieldValidation(true, 2, 30, "^[A-Z]+$",
            new BigDecimal("1.50"), new BigDecimal("99.25"), List.of("在建", "投产"));

        String json = Json.toJson(source);
        assertThat(json).contains("\"required\":true", "\"minLength\":2", "\"maxLength\":30",
            "\"pattern\":\"^[A-Z]+$\"", "\"options\":[\"在建\",\"投产\"]");

        CustomFieldValidation read = Json.fromJson(json, true);
        assertThat(read).isEqualTo(source);
    }

    @Test
    @DisplayName("无约束只写 required=false 与空 options（NON_NULL 省掉其余键），读回 NONE")
    void emptyValidationRoundTrip() {
        assertThat(Json.toJson(CustomFieldValidation.NONE)).isEqualTo("{\"required\":false,\"options\":[]}");
        assertThat(Json.fromJson("{\"options\":[]}", false))
            .isEqualTo(CustomFieldValidation.NONE);
        // 手工写入的 {} 也要能读
        assertThat(Json.fromJson("{}", false)).isEqualTo(CustomFieldValidation.NONE);
    }

    @Test
    @DisplayName("jsonb 字面量 null 当作无约束，不抛 NPE；必填仍取列值")
    void jsonNullLiteralFallsBackToNone() {
        CustomFieldValidation read = Json.fromJson("null", true);
        assertThat(read.required()).isTrue();
        assertThat(read.options()).isEmpty();
        assertThat(read.minLength()).isNull();
    }

    @Test
    @DisplayName("空白 JSON 文本按无约束处理")
    void blankJsonFallsBackToNone() {
        assertThat(Json.fromJson("   ", false)).isEqualTo(CustomFieldValidation.NONE);
    }

    @Test
    @DisplayName("未知关键字被忽略，已知键照常生效")
    void unknownKeysIgnored() {
        CustomFieldValidation read = Json.fromJson(
            "{\"minLength\":5,\"format\":\"email\",\"required\":false}", true);
        assertThat(read.minLength()).isEqualTo(5);
        assertThat(read.required()).isTrue();
    }

    @Test
    @DisplayName("不是 JSON 对象（字符串/数组/数字）报 E30505")
    void nonObjectJsonRejected() {
        for (String bad : List.of("\"oops\"", "[1,2]", "123")) {
            assertThatThrownBy(() -> Json.fromJson(bad, false))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).code())
                    .isEqualTo(ErrorCode.E30505));
        }
    }

    @Test
    @DisplayName("JSON 里 minLength 为字符串等脏类型同样报 E30505")
    void wrongValueTypeRejected() {
        assertThatThrownBy(() -> Json.fromJson("{\"minLength\":\"abc\"}", false))
            .isInstanceOf(BusinessException.class);
    }
}