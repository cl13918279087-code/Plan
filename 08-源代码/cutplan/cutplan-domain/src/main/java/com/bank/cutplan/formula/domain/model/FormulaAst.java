package com.bank.cutplan.formula.domain.model;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * 公式抽象语法树（T-S5-02）。
 *
 * <p>为什么只用五种节点：自定义列要的是「算得出一个数」，
 * 不是一门脚本语言。语句、赋值、循环一旦进来，就得考虑耐久化、
 * 执行超时与恶意公式沙箱，而业务侧真正想要的只是四则运算加几个聚合函数。
 *
 * <p>数值统一用 {@link BigDecimal}：工期与金额都在这条链上，
 * 用 double 会在「0.1 + 0.2」这类地方给出 0.30000000000000004，
 * 导出到 Excel 后业务方一眼就看出不对。
 */
public sealed interface FormulaAst {

    /** 数字字面量。 */
    record Num(BigDecimal value) implements FormulaAst {
        public Num {
            Objects.requireNonNull(value, "value");
        }
    }

    /** 字段引用，写成 {@code {fieldKey}}。 */
    record Field(String key) implements FormulaAst {
        public Field {
            Objects.requireNonNull(key, "key");
        }
    }

    /** 二元运算：算术四则与比较。比较返回 1/0，供 IF 当条件用。 */
    record Binary(BinOp op, FormulaAst left, FormulaAst right) implements FormulaAst {
        public Binary {
            Objects.requireNonNull(op, "op");
            Objects.requireNonNull(left, "left");
            Objects.requireNonNull(right, "right");
        }
    }

    /** 一元运算，目前只有取负。 */
    record Unary(char op, FormulaAst operand) implements FormulaAst {
        public Unary {
            Objects.requireNonNull(operand, "operand");
        }
    }

    /** 函数调用，如 {@code ROUND({总工期} / 60, 0)}。 */
    record Call(String name, List<FormulaAst> args) implements FormulaAst {
        public Call {
            Objects.requireNonNull(name, "name");
            args = List.copyOf(args);
        }
    }

    /** 二元运算符。 */
    enum BinOp {
        /** 加。 */
        ADD("+"),
        /** 减。 */
        SUB("-"),
        /** 乘。 */
        MUL("*"),
        /** 除。 */
        DIV("/"),
        /** 等于。 */
        EQ("="),
        /** 不等于。 */
        NE("!="),
        /** 大于。 */
        GT(">"),
        /** 大于等于。 */
        GE(">="),
        /** 小于。 */
        LT("<"),
        /** 小于等于。 */
        LE("<=");

        private final String symbol;

        BinOp(String symbol) {
            this.symbol = symbol;
        }

        /** 源码里的写法，报错时原样还给用户。 */
        public String symbol() {
            return symbol;
        }
    }
}