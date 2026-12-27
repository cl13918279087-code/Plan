package com.bank.cutplan.formula.domain.model;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.Locale;
import java.util.Objects;

/**
 * 摘要任务上公式列的取值规则（4.20，F-4.20.3）。
 *
 * <p>两条路结果不同，且必须<b>逐列</b>可选而不是全局约定：
 * <ul>
 *   <li>{@link #SELF}：按摘要任务自身字段代入公式（存量行为，缺省值）</li>
 *   <li>{@link #AGGREGATE}：把直接子任务在该列上的值按 {@link AggregationFunction} 聚合</li>
 * </ul>
 *
 * <p>缺省 {@code SELF}：升级前的列全部按自身字段算，改默认值会让存量报表数字静默变化。
 */
public enum SummaryRule {

    /** 按摘要任务自身字段计算（缺省）。 */
    SELF,
    /** 对直接子任务的列值聚合。 */
    AGGREGATE;

    /** 缺省规则。 */
    public static final SummaryRule DEFAULT = SELF;

    /**
     * 解析外部传入的规则（大小写不敏感）。
     *
     * @param raw 原始文本；null/空白返回缺省规则
     * @return 规则
     */
    public static SummaryRule parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.E10001, "不支持的摘要取值规则：" + raw);
        }
    }

    /**
     * 解析已持久化/强类型的值，null 时回落缺省。
     *
     * @param rule 规则
     * @return 非空规则
     */
    public static SummaryRule orDefault(SummaryRule rule) {
        return Objects.requireNonNullElse(rule, DEFAULT);
    }
}
