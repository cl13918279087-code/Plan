package com.bank.cutplan.formula.domain.service;

import com.bank.cutplan.formula.domain.model.FormulaAst;
import com.bank.cutplan.formula.domain.model.FormulaAst.BinOp;
import com.bank.cutplan.formula.domain.model.FormulaAst.Binary;
import com.bank.cutplan.formula.domain.model.FormulaAst.Call;
import com.bank.cutplan.formula.domain.model.FormulaAst.Field;
import com.bank.cutplan.formula.domain.model.FormulaAst.Num;
import com.bank.cutplan.formula.domain.model.FormulaAst.Unary;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 公式解析器（T-S5-02）：手写递归下降，把表达式文本变成 {@link FormulaAst}。
 *
 * <p>为什么手写而不是引 ANTLR：文法只有五层、三百行不到，
 * 引入代码生成器会给构建加一个必须跟着版本走的插件，
 * 而解析失败时能对着源码改一行，比对着 .g4 文件调更实际。
 *
 * <p>优先级（低到高）：比较 → 加减 → 乘除 → 取负 → 原子。
 * 比较放在最低是有意的：{@code IF({a} + 1 > {b}, 1, 0)} 里，
 * 加法必须先算完再比，否则条件会退化成「{@code a} 与 {@code 1 > b} 比较」。
 */
public final class FormulaParser {

    private static final int ZERO = 0;

    private final String text;
    private int pos;

    private FormulaParser(String text) {
        this.text = text;
    }

    /**
     * 解析表达式。
     *
     * @param expression 公式文本，如 {@code ROUND({总工期} / 60, 1)}
     * @return 抽象语法树
     * @throws BusinessException 表达式为空或语法错误（E30502）
     */
    public static FormulaAst parse(String expression) {
        if (expression == null || expression.isBlank()) {
            // 空公式不是「算出 0」：配置错了就该在保存时被拒，而不是上线后显示一列 0
            throw new BusinessException(ErrorCode.E30502, "表达式为空");
        }
        FormulaParser parser = new FormulaParser(expression);
        FormulaAst ast = parser.comparison();
        parser.skipSpaces();
        if (!parser.atEnd()) {
            throw parser.syntax("表达式未结束");
        }
        return ast;
    }

    // ------------------------------------------------------------------
    // 文法各层
    // ------------------------------------------------------------------

    private FormulaAst comparison() {
        FormulaAst left = additive();
        BinOp op = tryComparison();
        while (op != null) {
            left = new Binary(op, left, additive());
            op = tryComparison();
        }
        return left;
    }

    private FormulaAst additive() {
        FormulaAst left = term();
        while (true) {
            skipSpaces();
            char c = peek();
            if (c != '+' && c != '-') {
                return left;
            }
            pos++;
            left = new Binary(c == '+' ? BinOp.ADD : BinOp.SUB, left, term());
        }
    }

    private FormulaAst term() {
        FormulaAst left = unary();
        while (true) {
            skipSpaces();
            char c = peek();
            if (c != '*' && c != '/') {
                return left;
            }
            pos++;
            left = new Binary(c == '*' ? BinOp.MUL : BinOp.DIV, left, unary());
        }
    }

    private FormulaAst unary() {
        skipSpaces();
        if (peek() == '-') {
            pos++;
            return new Unary('-', unary());
        }
        return primary();
    }

    private FormulaAst primary() {
        skipSpaces();
        if (atEnd()) {
            throw syntax("缺少操作数");
        }
        char c = peek();
        if (c == '(') {
            pos++;
            FormulaAst inner = comparison();
            expect(')');
            return inner;
        }
        if (c == '{') {
            return new Field(fieldKey());
        }
        if (isDigit(c)) {
            return new Num(number());
        }
        if (isIdentifierStart(c)) {
            return call();
        }
        throw syntax("无法识别的字符");
    }

    // ------------------------------------------------------------------
    // 原子
    // ------------------------------------------------------------------

    private String fieldKey() {
        pos++;
        int start = pos;
        while (!atEnd() && peek() != '}') {
            pos++;
        }
        if (atEnd()) {
            throw syntax("字段引用缺少右花括号");
        }
        String key = text.substring(start, pos).trim();
        pos++;
        if (key.isEmpty()) {
            throw syntax("字段引用为空");
        }
        return key;
    }

    private BigDecimal number() {
        int start = pos;
        while (!atEnd() && isDigit(peek())) {
            pos++;
        }
        if (!atEnd() && peek() == '.') {
            pos++;
            if (atEnd() || !isDigit(peek())) {
                throw syntax("小数点后缺数字");
            }
            while (!atEnd() && isDigit(peek())) {
                pos++;
            }
        }
        return new BigDecimal(text.substring(start, pos));
    }

    private FormulaAst call() {
        int start = pos;
        while (!atEnd() && isIdentifierPart(peek())) {
            pos++;
        }
        String name = text.substring(start, pos).toUpperCase(Locale.ROOT);
        skipSpaces();
        expect('(');
        List<FormulaAst> args = new ArrayList<>();
        skipSpaces();
        if (peek() != ')') {
            args.add(comparison());
            skipSpaces();
            while (peek() == ',') {
                pos++;
                args.add(comparison());
                skipSpaces();
            }
        }
        expect(')');
        return new Call(name, args);
    }

    // ------------------------------------------------------------------
    // 词法助手
    // ------------------------------------------------------------------

    private BinOp tryComparison() {
        skipSpaces();
        char c = peek();
        switch (c) {
            case '=' -> {
                pos++;
                return BinOp.EQ;
            }
            case '>' -> {
                pos++;
                if (peek() == '=') {
                    pos++;
                    return BinOp.GE;
                }
                return BinOp.GT;
            }
            case '<' -> {
                pos++;
                if (peek() == '=') {
                    pos++;
                    return BinOp.LE;
                }
                return BinOp.LT;
            }
            case '!' -> {
                if (pos + 1 < text.length() && text.charAt(pos + 1) == '=') {
                    pos += 2;
                    return BinOp.NE;
                }
                // 单独的 '!' 不是任何合法运算，早报比留到求值期报含糊得多
                throw syntax("'!' 后应为 '='");
            }
            default -> {
                return null;
            }
        }
    }

    private void expect(char c) {
        skipSpaces();
        if (peek() != c) {
            throw syntax("缺少「" + c + "」");
        }
        pos++;
    }

    private void skipSpaces() {
        while (!atEnd() && Character.isWhitespace(peek())) {
            pos++;
        }
    }

    private char peek() {
        return atEnd() ? '\0' : text.charAt(pos);
    }

    private boolean atEnd() {
        return pos >= text.length();
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isIdentifierStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    private static boolean isIdentifierPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private BusinessException syntax(String detail) {
        String near = atEnd() ? "表达式末尾"
            : "第 " + Math.max(pos + 1, ZERO + 1) + " 个字符「" + text.charAt(pos) + "」";
        return new BusinessException(ErrorCode.E30502, detail + "（" + near + "）");
    }
}