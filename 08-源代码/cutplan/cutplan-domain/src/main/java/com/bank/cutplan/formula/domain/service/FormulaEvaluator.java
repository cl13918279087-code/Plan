package com.bank.cutplan.formula.domain.service;

import com.bank.cutplan.formula.domain.model.FormulaAst;
import com.bank.cutplan.formula.domain.model.FormulaAst.BinOp;
import com.bank.cutplan.formula.domain.model.FormulaAst.Binary;
import com.bank.cutplan.formula.domain.model.FormulaAst.Call;
import com.bank.cutplan.formula.domain.model.FormulaAst.Field;
import com.bank.cutplan.formula.domain.model.FormulaAst.Num;
import com.bank.cutplan.formula.domain.model.FormulaAst.Unary;
import com.bank.cutplan.formula.domain.model.FormulaContext;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * 公式求值器（T-S5-02）。
 *
 * <p>两条关键约定：
 * <ol>
 *   <li>除法固定 scale=4 再交给列精度四舍五入 —— 先截到 2 位再乘回去，
 *       误差会被放大成「工期差一天」这种业务能看见的错</li>
 *   <li>{@code IF} 分支<b>惰性求值</b> —— 业务防除零的标准写法是
 *       {@code IF({b}=0, 0, {a}/{b})}，若两个分支都先算，
 *       防除零就变成「先崩一次再判断」，这条公式根本没法用</li>
 * </ol>
 */
public final class FormulaEvaluator {

    private static final int DIV_SCALE = 4;
    private static final int MAX_ARGS = 3;

    /**
     * 求值。
     *
     * @param ast 语法树
     * @param ctx 当前行的字段值
     * @return 计算结果
     * @throws BusinessException 字段缺失（E30504）或表达式不可求值（E30502）
     */
    public BigDecimal evaluate(FormulaAst ast, FormulaContext ctx) {
        if (ast instanceof Num num) {
            return num.value();
        }
        if (ast instanceof Field field) {
            return ctx.number(field.key());
        }
        if (ast instanceof Unary unary) {
            return evaluate(unary.operand(), ctx).negate();
        }
        if (ast instanceof Binary binary) {
            return binary(binary, ctx);
        }
        if (ast instanceof Call call) {
            return call(call, ctx);
        }
        throw new BusinessException(ErrorCode.E30502, "无法识别的表达式节点");
    }

    private BigDecimal binary(Binary node, FormulaContext ctx) {
        BigDecimal left = evaluate(node.left(), ctx);
        BigDecimal right = evaluate(node.right(), ctx);
        return switch (node.op()) {
            case ADD -> left.add(right);
            case SUB -> left.subtract(right);
            case MUL -> left.multiply(right);
            case DIV -> divide(left, right);
            case EQ -> bool(left.compareTo(right) == 0);
            case NE -> bool(left.compareTo(right) != 0);
            case GT -> bool(left.compareTo(right) > 0);
            case GE -> bool(left.compareTo(right) >= 0);
            case LT -> bool(left.compareTo(right) < 0);
            case LE -> bool(left.compareTo(right) <= 0);
        };
    }

    private BigDecimal divide(BigDecimal left, BigDecimal right) {
        if (right.signum() == 0) {
            // 除零在公式里几乎总是「另一列还没填」，报错比给个 null 更容易定位
            throw new BusinessException(ErrorCode.E30502, "除数为 0");
        }
        return left.divide(right, DIV_SCALE, RoundingMode.HALF_UP);
    }

    private BigDecimal call(Call node, FormulaContext ctx) {
        String name = node.name();
        return switch (name) {
            case "SUM" -> aggregate(node.args(), ctx, Aggregate.SUM);
            case "AVG" -> aggregate(node.args(), ctx, Aggregate.AVG);
            case "MIN" -> aggregate(node.args(), ctx, Aggregate.MIN);
            case "MAX" -> aggregate(node.args(), ctx, Aggregate.MAX);
            case "ROUND" -> round(node, ctx);
            case "IF" -> when(node, ctx);
            case "DAYS" -> days(node, ctx);
            default -> throw new BusinessException(ErrorCode.E30502, "不支持的函数 " + name);
        };
    }

    private BigDecimal aggregate(List<FormulaAst> args, FormulaContext ctx, Aggregate kind) {
        if (args.isEmpty()) {
            throw new BusinessException(ErrorCode.E30502, kind.name() + " 至少需要一个参数");
        }
        List<BigDecimal> values = new ArrayList<>(args.size());
        for (FormulaAst arg : args) {
            values.add(evaluate(arg, ctx));
        }
        return kind.reduce(values);
    }

    private BigDecimal round(Call node, FormulaContext ctx) {
        requireArgs(node, 2);
        BigDecimal value = evaluate(node.args().get(0), ctx);
        BigDecimal digits = evaluate(node.args().get(1), ctx);
        // 位数必须是整数：ROUND(x, 1.5) 没有意义，截断只会让结果看起来「差不多对」
        int scale = digits.stripTrailingZeros().scale() <= 0 ? digits.intValueExact() : -1;
        if (scale < 0 || scale > 10) {
            throw new BusinessException(ErrorCode.E30502, "ROUND 的位数必须是 0~10 的整数");
        }
        return value.setScale(scale, RoundingMode.HALF_UP);
    }

    private BigDecimal when(Call node, FormulaContext ctx) {
        requireArgs(node, MAX_ARGS);
        boolean condition = evaluate(node.args().get(0), ctx).signum() != 0;
        // 只算命中的那一支，见类注释里的防除零用法
        return evaluate(node.args().get(condition ? 1 : 2), ctx);
    }

    private BigDecimal days(Call node, FormulaContext ctx) {
        requireArgs(node, 2);
        // DAYS 要的是「日期差」，参数必须是日期字段本身；
        // 允许任意表达式会让 DAYS({a}+1, {b}) 这种写法在求值期才暴露类型错误
        int days = (int) ChronoUnit.DAYS.between(dateArg(node.args().get(0), ctx),
            dateArg(node.args().get(1), ctx));
        return BigDecimal.valueOf(days);
    }

    private java.time.LocalDate dateArg(FormulaAst arg, FormulaContext ctx) {
        if (!(arg instanceof Field field)) {
            throw new BusinessException(ErrorCode.E30502, "DAYS 的参数必须是日期字段");
        }
        return ctx.date(field.key());
    }

    private void requireArgs(Call node, int expected) {
        if (node.args().size() != expected) {
            throw new BusinessException(ErrorCode.E30502,
                node.name() + " 需要 " + expected + " 个参数，实际 " + node.args().size());
        }
    }

    private static BigDecimal bool(boolean value) {
        return value ? BigDecimal.ONE : BigDecimal.ZERO;
    }

    /** 聚合函数的行为差异只在归约方式上，枚举把四个函数收在一处。 */
    private enum Aggregate {
        SUM {
            @Override
            BigDecimal reduce(List<BigDecimal> values) {
                BigDecimal sum = BigDecimal.ZERO;
                for (BigDecimal value : values) {
                    sum = sum.add(value);
                }
                return sum;
            }
        },
        AVG {
            @Override
            BigDecimal reduce(List<BigDecimal> values) {
                BigDecimal sum = SUM.reduce(values);
                return sum.divide(BigDecimal.valueOf(values.size()), DIV_SCALE, RoundingMode.HALF_UP);
            }
        },
        MIN {
            @Override
            BigDecimal reduce(List<BigDecimal> values) {
                return values.stream().min(BigDecimal::compareTo)
                    .orElseThrow(() -> new BusinessException(ErrorCode.E30502, "MIN 无值"));
            }
        },
        MAX {
            @Override
            BigDecimal reduce(List<BigDecimal> values) {
                return values.stream().max(BigDecimal::compareTo)
                    .orElseThrow(() -> new BusinessException(ErrorCode.E30502, "MAX 无值"));
            }
        };

        abstract BigDecimal reduce(List<BigDecimal> values);
    }
}