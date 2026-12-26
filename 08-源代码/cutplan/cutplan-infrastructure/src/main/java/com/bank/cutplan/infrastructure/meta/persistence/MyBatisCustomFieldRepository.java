package com.bank.cutplan.infrastructure.meta.persistence;

import com.bank.cutplan.infrastructure.support.InfrastructureJson;
import com.bank.cutplan.meta.domain.model.CustomField;
import com.bank.cutplan.meta.domain.model.CustomFieldType;
import com.bank.cutplan.meta.domain.model.CustomFieldValidation;
import com.bank.cutplan.meta.domain.repository.CustomFieldRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 自定义字段仓储的 MyBatis 实现（S-18b）。
 *
 * <p>两个口径写在这里（领域层看不到库结构，只能由仓储负责对齐）：
 * <ul>
 *   <li>{@code required} 以 {@code is_required} 列为准，其余约束（长度/范围/正则/选项）
 *       存在 {@code validation} jsonb 里。读取时用列值重建 {@link CustomFieldValidation}，
 *       所以两处不一致时不会「读出来和库里看起来不一样」却没人发现</li>
 *   <li>jsonb 里的未知关键字（如 {@code format}）直接忽略：完整 JSON Schema 不在 4.19.3
 *       承诺范围内，遇到一个陌生键就报错会让存量/手工写入的配置整条读不出来</li>
 * </ul>
 */
@Component
public class MyBatisCustomFieldRepository implements CustomFieldRepository {

    /** 反序列化放宽未知键；写成静态不可变副本，避免污染全局 {@link InfrastructureJson}。 */
    private static final ObjectMapper READER = InfrastructureJson.mapper().copy()
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final CustomFieldMapper mapper;

    public MyBatisCustomFieldRepository(CustomFieldMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<CustomField> findById(long id) {
        return Optional.ofNullable(mapper.findById(id)).map(MyBatisCustomFieldRepository::toDomain);
    }

    @Override
    public Optional<CustomField> findByPlanAndKey(long planId, String fieldKey) {
        return Optional.ofNullable(mapper.findByPlanAndKey(planId, fieldKey))
            .map(MyBatisCustomFieldRepository::toDomain);
    }

    @Override
    public List<CustomField> listByPlan(long planId) {
        return mapper.listByPlan(planId).stream()
            .map(MyBatisCustomFieldRepository::toDomain)
            .toList();
    }

    @Override
    public CustomField insert(CustomField field, long operatorId) {
        if (field.planId() == null) {
            // meta_custom_field.field_scope='PLAN' 要求 plan_id 非空；全局字段库 4.19.2 未定，
            // 这里显式拒绝而不是偷偷写成 TASK 作用域（那会让全局列混进计划列列表）
            throw new BusinessException(ErrorCode.E30505, "本阶段只支持计划级自定义字段");
        }
        CustomFieldMapper.CustomFieldRow row = new CustomFieldMapper.CustomFieldRow();
        row.planId = field.planId();
        row.fieldKey = field.fieldKey();
        row.fieldName = field.fieldName();
        row.fieldType = field.fieldType().name();
        row.isRequired = field.validation().required();
        row.validation = ValidationJson.toJson(field.validation());
        row.sortNo = field.sortNo();
        mapper.insert(row, operatorId);
        return new CustomField(row.id, field.planId(), field.fieldKey(), field.fieldName(),
            field.fieldType(), field.validation(), field.sortNo());
    }

    @Override
    public int softDelete(long id, long operatorId) {
        return mapper.softDelete(id, operatorId);
    }

    private static CustomField toDomain(CustomFieldMapper.CustomFieldRow row) {
        return new CustomField(row.id, row.planId, row.fieldKey, row.fieldName,
            CustomFieldType.fromDb(row.fieldType),
            ValidationJson.fromJson(row.validation, Boolean.TRUE.equals(row.isRequired)),
            row.sortNo == null ? 0 : row.sortNo);
    }

    /**
     * {@code validation} jsonb 与 {@link CustomFieldValidation} 的映射。
     *
     * <p>写出的键与 4.19.3 点名的五项 + {@code required} 一致；{@code required} 同时落到
     * {@code is_required} 列，读回时以列为准。
     */
    static final class ValidationJson {

        private ValidationJson() {
        }

        static String toJson(CustomFieldValidation validation) {
            Shape shape = new Shape();
            shape.required = validation.required();
            shape.minLength = validation.minLength();
            shape.maxLength = validation.maxLength();
            shape.pattern = validation.pattern();
            shape.minimum = validation.minimum();
            shape.maximum = validation.maximum();
            shape.options = validation.options();
            try {
                return InfrastructureJson.mapper().writeValueAsString(shape);
            } catch (JsonProcessingException e) {
                // 全是字符串/数字/布尔，序列化失败只可能是实现坏了
                throw new IllegalStateException("validation 序列化失败", e);
            }
        }

        static CustomFieldValidation fromJson(String json, boolean required) {
            if (json == null || json.isBlank()) {
                return new CustomFieldValidation(required, null, null, null, null, null, List.of());
            }
            Shape shape;
            try {
                shape = READER.readValue(json, Shape.class);
            } catch (JsonProcessingException e) {
                throw new BusinessException(ErrorCode.E30505, "validation 不是合法 JSON 对象");
            }
            if (shape == null) {
                // jsonb 字面量 'null'：当作无约束，required 仍取列值
                return new CustomFieldValidation(required, null, null, null, null, null, List.of());
            }
            return new CustomFieldValidation(required, shape.minLength, shape.maxLength,
                shape.pattern, shape.minimum, shape.maximum, shape.options);
        }

        /** 传输形状：字段类型用包装类，允许 JSON 中缺键。 */
        @JsonIgnoreProperties(ignoreUnknown = true)
        static final class Shape {
            public Boolean required;
            public Integer minLength;
            public Integer maxLength;
            public String pattern;
            public BigDecimal minimum;
            public BigDecimal maximum;
            public List<String> options;
        }
    }
}