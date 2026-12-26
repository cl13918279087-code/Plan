package com.bank.cutplan.meta.domain.model;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 自定义字段校验配置，对应 {@code meta_custom_field.validation} 的 JSON Schema 子集（4.19.3）。
 *
 * <p>只支持需求点名的五项：必填（{@code required}）、长度（{@code minLength}/{@code maxLength}）、
 * 数值范围（{@code minimum}/{@code maximum}）、正则（{@code pattern}）、
 * 以及 ENUM 的选项集（{@code options}）。完整 JSON Schema 的关键字（allOf/oneOf/format/…）
 * 一律不认——认了就得引一套完整实现，校验口径还会随库版本漂移。
 *
 * <p>构造期就把互相矛盾或写坏的配置拦下来（{@code E30505}），
 * 不能等到某个任务保存时才发现「正则编译不了」——那时用户只会看到 500。
 */
public record CustomFieldValidation(boolean required, Integer minLength, Integer maxLength,
                                    String pattern, BigDecimal minimum, BigDecimal maximum,
                                    List<String> options) {

    /** 无任何约束（字段全部可选、不设范围）。 */
    public static final CustomFieldValidation NONE =
        new CustomFieldValidation(false, null, null, null, null, null, List.of());

    public CustomFieldValidation {
        options = options == null ? List.of() : List.copyOf(nonNullOptions(options));
        check(minLength == null || minLength >= 0, "minLength 不能为负");
        check(maxLength == null || maxLength >= 0, "maxLength 不能为负");
        check(minLength == null || maxLength == null || minLength <= maxLength,
            "minLength 不能大于 maxLength");
        check(minimum == null || maximum == null || minimum.compareTo(maximum) <= 0,
            "minimum 不能大于 maximum");
        check(options.stream().noneMatch(String::isBlank), "options 不能包含空白项");
        check(new HashSet<>(options).size() == options.size(), "options 不能重复");
        if (pattern != null) {
            try {
                Pattern.compile(pattern);
            } catch (PatternSyntaxException e) {
                throw new BusinessException(ErrorCode.E30505, "pattern 不是合法正则");
            }
        }
    }

    private static void check(boolean condition, String reason) {
        if (!condition) {
            throw new BusinessException(ErrorCode.E30505, reason);
        }
    }

    /** {@code List.copyOf} 遇 null 直接抛 NPE，先把 null 项转成可读的 E30505。 */
    private static List<String> nonNullOptions(List<String> options) {
        check(options.stream().noneMatch(Objects::isNull), "options 不能包含空值");
        return options;
    }

    /** 编译后的正则；未配置时为 {@code null}。 */
    public Pattern compiledPattern() {
        return pattern == null ? null : Pattern.compile(pattern);
    }
}
