package com.bank.cutplan.application.formula;

import com.bank.cutplan.formula.domain.model.AggregationFunction;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * 汇总行聚合（4.20，F-4.20.1 / F-4.20.2）。
 *
 * <p>两条口径是这个类存在的理由：
 * <ol>
 *   <li><b>范围必须显式</b>：聚合的输入行由调用方给定（全部任务或筛选后可见任务），
 *       基数一律随结果回传。不给基数，审计时「这张报表的合计为什么和导出不一样」无法回答</li>
 *   <li><b>失败格不当作 0 参与聚合</b>：某行该列算不出来（未排期、数据缺失）时不进样本，
 *       并用失败数单独回传；把失败当 0 参与 AVG，会得到一个人为拉低的假均值</li>
 * </ol>
 *
 * <p>聚合在已求值的结果上做，不重新求值：同一份数字口径只有一处，报表数字与明细永远对得上。
 */
public final class FormulaAggregator {

    private FormulaAggregator() {
    }

    /**
     * 对一列的若干行结果做聚合。
     *
     * @param function 聚合方式
     * @param values   各行的该列值（{@code null} 表示该行该列失败或缺失，不参与聚合）
     * @param failed   不参与聚合的行数（失败格），随结果回传
     * @param decimals 结果小数位（SUM/AVG 四舍五入；MIN/MAX 取原值）
     * @return 汇总值；样本为空时为 {@code null}（不返回 0）
     */
    public static Summary summarize(AggregationFunction function, Collection<BigDecimal> values,
                                    int failed, int decimals) {
        Objects.requireNonNull(function, "function");
        Objects.requireNonNull(values, "values");
        if (failed < 0) {
            throw new IllegalArgumentException("failed must not be negative");
        }
        List<BigDecimal> samples = new ArrayList<>(values.size());
        for (BigDecimal value : values) {
            if (value != null) {
                samples.add(value);
            }
        }
        int count = samples.size();
        BigDecimal aggregated = aggregate(function, samples, Math.max(0, decimals));
        // COUNT 是整数计数，不跟列的小数位补零（基数写成 2.00 会让人误以为是数值求和）
        BigDecimal scaled = aggregated == null || function == AggregationFunction.COUNT
            ? aggregated : aggregated.setScale(Math.max(0, decimals), RoundingMode.HALF_UP);
        return new Summary(function, scaled, count, failed, count + failed);
    }

    /**
     * 校验聚合方式与列值类型是否相容。
     *
     * @param function 聚合方式
     * @param type     列值类型
     */
    public static void requireCompatible(AggregationFunction function,
                                         AggregationFunction.ValueType type) {
        if (!function.supports(type)) {
            throw new BusinessException(ErrorCode.E10001,
                "聚合方式 " + function + " 不支持 " + type + " 类型");
        }
    }

    private static BigDecimal aggregate(AggregationFunction function, List<BigDecimal> samples,
                                        int scale) {
        if (function == AggregationFunction.COUNT) {
            // 零行计数的答案是 0，不是「算不出来」；SUM/AVG/MIN/MAX 零行才是空值
            return BigDecimal.valueOf(samples.size());
        }
        if (samples.isEmpty()) {
            return null;
        }
        return switch (function) {
            case SUM -> samples.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            case AVG -> samples.stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(samples.size()), scale, RoundingMode.HALF_UP);
            case MIN -> samples.stream().min(BigDecimal::compareTo).orElseThrow();
            case MAX -> samples.stream().max(BigDecimal::compareTo).orElseThrow();
            case COUNT -> throw new IllegalStateException("COUNT 已在空样本判断前返回");
        };
    }

    /**
     * 一列的汇总结果。
     *
     * @param function    聚合方式
     * @param value       汇总值；样本为空时为 {@code null}
     * @param sampleCount 参与聚合的行数（基数）
     * @param failedCount 不参与聚合的失败行数
     * @param rowCount    本次聚合范围的总行数（= 基数 + 失败数）
     */
    public record Summary(AggregationFunction function, BigDecimal value, int sampleCount,
                          int failedCount, int rowCount) {
    }
}