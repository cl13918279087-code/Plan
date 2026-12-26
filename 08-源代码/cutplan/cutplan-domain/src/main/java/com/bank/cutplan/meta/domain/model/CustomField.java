package com.bank.cutplan.meta.domain.model;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;

/**
 * 手工录入自定义字段定义（需求 4.19，映射 {@code meta_custom_field} 中非 FORMULA 的行）。
 *
 * <p>作用域口径（4.19.2）：{@code planId} 非空即计划级列定义，值为任务级
 * （存在 {@code task_custom_value.values} 的 JSON 对象里，键为 {@code fieldKey}）。
 * 本阶段只落计划级定义，{@code planId == null} 的全局字段库不在这里实现，
 * 避免出现「计划级定义被全局字段库覆盖」的第二套合并逻辑。
 *
 * @param id         主键；未保存时为 {@code null}
 * @param planId     所属计划（非空即计划级）
 * @param fieldKey   列键，与公式引用共用同一命名空间
 * @param fieldName  展示标题
 * @param fieldType  TEXT / NUMBER / DATE / ENUM
 * @param validation 校验配置；{@code null} 视为无约束
 * @param sortNo     展示顺序，0 起
 */
public record CustomField(Long id, Long planId, String fieldKey, String fieldName,
                          CustomFieldType fieldType, CustomFieldValidation validation, int sortNo) {

    /** 列键最大长度，与 {@code meta_custom_field.field_key varchar(50)} 一致。 */
    public static final int MAX_KEY_LENGTH = 50;

    /** 标题最大长度，与 {@code meta_custom_field.field_name varchar(100)} 一致。 */
    public static final int MAX_NAME_LENGTH = 100;

    public CustomField {
        if (fieldKey == null || fieldKey.isBlank() || fieldKey.length() > MAX_KEY_LENGTH) {
            throw new BusinessException(ErrorCode.E30505, "fieldKey 不能为空且不超过 50 字符");
        }
        if (fieldName == null || fieldName.isBlank() || fieldName.length() > MAX_NAME_LENGTH) {
            throw new BusinessException(ErrorCode.E30505, "fieldName 不能为空且不超过 100 字符");
        }
        if (fieldType == null) {
            throw new BusinessException(ErrorCode.E30505, "fieldType 不能为空");
        }
        if (validation == null) {
            validation = CustomFieldValidation.NONE;
        }
        if (sortNo < 0) {
            throw new BusinessException(ErrorCode.E30505, "sortNo 不能为负");
        }
    }

    /** 是否为计划级列定义（4.19.2：{@code plan_id} 非空即计划级）。 */
    public boolean isPlanScoped() {
        return planId != null;
    }

    /**
     * 按本字段配置校验一个任务级取值。
     *
     * @return {@code null} 表示通过；否则为可读的失败原因
     */
    public String validateValue(Object raw) {
        return CustomFieldValueValidator.validate(fieldType, validation, raw);
    }
}
