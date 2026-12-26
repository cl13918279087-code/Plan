package com.bank.cutplan.application.meta;

import com.bank.cutplan.meta.domain.model.CustomField;
import com.bank.cutplan.meta.domain.model.CustomFieldValidation;

/**
 * 自定义字段定义的对外视图（需求 4.19.2，S-18c）。
 *
 * <p>{@code validation} 原样透出（含 {@code required} 与各约束），
 * 前端配置页与录入页要的是同一份约束，不另做一套「前端自己再写死一遍」的规则。
 */
public record CustomFieldView(long id, long planId, String fieldKey, String fieldName,
                              String fieldType, CustomFieldValidation validation, int sortNo) {

    public static CustomFieldView of(CustomField field) {
        return new CustomFieldView(field.id(), field.planId(), field.fieldKey(), field.fieldName(),
            field.fieldType().name(), field.validation(), field.sortNo());
    }
}
