package com.bank.cutplan.meta.domain.model;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;

/**
 * 二期手工录入自定义字段类型（需求 4.19.1）。
 *
 * <p>只覆盖 V2.0 承诺落地的四类：{@code TEXT}/{@code NUMBER}/{@code DATE}/{@code ENUM}。
 * {@code FORMULA} 由公式列自己管理（{@code FormulaColumn}），不放进这个枚举——
 * 公式列有表达式、小数位、版本号等一整套语义，混进来会让每个 switch 都要多写一个死分支。
 *
 * <p>枚举名与 {@code meta_custom_field.field_type} 的取值一一对应（大写），
 * 改名等于改库里的存量数据。
 */
public enum CustomFieldType {

    /** 单行文本。 */
    TEXT,
    /** 数值（十进制，落库为字符串避免浮点误差）。 */
    NUMBER,
    /** 日期（ISO-8601 {@code yyyy-MM-dd}，不含时间）。 */
    DATE,
    /** 枚举（选项集放在 {@code validation.options}）。 */
    ENUM;

    /**
     * 从库里的 {@code field_type} 还原类型。
     *
     * <p>未知值直接报配置非法（{@code E30505}）而不是返回 null：
     * 返回 null 会让后续校验静默跳过，等于「脏数据直接放行」。
     */
    public static CustomFieldType fromDb(String dbValue) {
        for (CustomFieldType type : values()) {
            if (type.name().equals(dbValue)) {
                return type;
            }
        }
        throw new BusinessException(ErrorCode.E30505, "未知字段类型：" + dbValue);
    }
}
