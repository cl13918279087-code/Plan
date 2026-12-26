package com.bank.cutplan.application.meta;

import com.bank.cutplan.meta.domain.model.CustomFieldType;
import com.bank.cutplan.meta.domain.model.CustomFieldValidation;

/**
 * 新建自定义字段的入参（需求 4.19.2/4.19.3，S-18c）。
 *
 * <p>不含 {@code sortNo}：展示顺序由服务端按「追加到末尾」分配，
 * 让客户端传序号等于把「两个人同时加列」变成一次序号撞车。
 *
 * @param fieldKey   列键（与公式列共用同一命名空间）
 * @param fieldName  展示标题
 * @param fieldType  四类手工字段之一
 * @param validation 校验配置；{@code null} 视为无约束
 */
public record CustomFieldCommand(String fieldKey, String fieldName, CustomFieldType fieldType,
                                 CustomFieldValidation validation) {
}
