package com.bank.cutplan.formula.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.formula.domain.model.FormulaAst;
import com.bank.cutplan.formula.domain.model.FormulaAst.BinOp;
import com.bank.cutplan.formula.domain.model.FormulaAst.Binary;
import com.bank.cutplan.formula.domain.model.FormulaAst.Call;
import com.bank.cutplan.formula.domain.model.FormulaAst.Field;
import com.bank.cutplan.formula.domain.model.FormulaAst.Num;
import com.bank.cutplan.formula.domain.model.FormulaAst.Unary;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 公式解析器（T-S5-02）。
 *
 * <p>为什么单独给解析器写一批用例，而不是只通过 {@link FormulaEvaluator} 间接覆盖：
 * 求值用例只能证明「算得对」，解析器的错误分支（少括号、少花括号、单独一个 {@code !}、
 * 小数点后没有数字）**在生产上都表现为「公式保存时被拒」**——它们的文案与位置
 * 是配置人员唯一能看到的线索；一旦被别的异常盖住，用户只会看到一句「语法错误」，
 * 不知道该改哪儿。
 *
 * <p>另一条：函数名大小写不敏感是**产品口径**（业务方写 `round` 不该被拒），
 * 但字段名大小写敏感（字段名来自列名，`{Progress}` 与 `{progress}` 是两回事）。
 */
@DisplayName("FormulaParser")
class FormulaParserTest {

    /**
     * 断言语义错误。
     *
     * <p>必须断言 {@code renderMessage()} 而不是 {@code getMessage()}：
     * 后者返回的是错误码模板「公式表达式语法错误：{0}」，占位符不会被填充，
     * 断言它等于什么都没断——这正是一次踩过的坑。
     */
    private static void assertSyntaxError(String bad, String... fragments) {
        assertThatThrownBy(() -> parse(bad))
            .as("公式：%s", bad)
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                BusinessException be = (BusinessException) e;
                assertThat(be.code()).isEqualTo(ErrorCode.E30502);
                if (fragments.length > 0) {
                    assertThat(be.renderMessage()).contains(fragments);
                }
            });
    }

    private static FormulaAst parse(String text) {
        return FormulaParser.parse(text);
    }

    // ---------- 数字 ----------

    @Test
    @DisplayName("整数与小数：字面量按 BigDecimal 原样保留，不被 double 化")
    void parsesNumbers() {
        assertThat(((Num) parse("42")).value()).isEqualByComparingTo("42");
        assertThat(((Num) parse("0.5")).value()).isEqualByComparingTo("0.5");
        assertThat(((Num) parse("007")).value()).isEqualByComparingTo("7");
        assertThat(((Num) parse("10.25")).value().scale()).isEqualTo(2);
    }

    @Test
    @DisplayName("小数点后没有数字：报语法错，不静默当成整数 1")
    void rejectsTrailingDot() {
        assertSyntaxError("1.", "小数点后缺数字");
        // 前导小数点不属于本文法：它既不是数字也不是标识符
        assertSyntaxError(".5", "无法识别的字符");
    }

    // ---------- 字段 ----------

    @Test
    @DisplayName("字段引用：花括号内原文去首尾空格，中间的空格保留（列名可能带空格）")
    void parsesFieldKey() {
        assertThat(((Field) parse("{工期}")).key()).isEqualTo("工期");
        assertThat(((Field) parse("{  总 工期  }")).key()).isEqualTo("总 工期");
    }

    @Test
    @DisplayName("字段引用缺右花括号 / 内容为空：分别报清，别让人对着「语法错误」猜")
    void rejectsBrokenFieldRefs() {
        assertSyntaxError("{工期", "字段引用缺少右花括号");
        assertSyntaxError("{}", "字段引用为空");
        assertSyntaxError("{   }", "字段引用为空");
    }

    // ---------- 运算与优先级 ----------

    @Test
    @DisplayName("比较最低：{a} + 1 > {b} 必须先算加法再比较")
    void comparisonIsLowestPrecedence() {
        FormulaAst ast = parse("{a} + 1 > {b}");

        assertThat(ast).isInstanceOf(Binary.class);
        Binary top = (Binary) ast;
        assertThat(top.op()).isEqualTo(BinOp.GT);
        assertThat(top.left()).isInstanceOf(Binary.class);
        assertThat(((Binary) top.left()).op()).isEqualTo(BinOp.ADD);
        assertThat(top.right()).isInstanceOf(Field.class);
    }

    @Test
    @DisplayName("六个比较运算符齐全：= > >= < <= !=（少一个就是一类公式配不出来）")
    void parsesAllComparisonOperators() {
        assertThat(((Binary) parse("1 = 1")).op()).isEqualTo(BinOp.EQ);
        assertThat(((Binary) parse("2 > 1")).op()).isEqualTo(BinOp.GT);
        assertThat(((Binary) parse("2 >= 1")).op()).isEqualTo(BinOp.GE);
        assertThat(((Binary) parse("1 < 2")).op()).isEqualTo(BinOp.LT);
        assertThat(((Binary) parse("1 <= 2")).op()).isEqualTo(BinOp.LE);
        assertThat(((Binary) parse("1 != 2")).op()).isEqualTo(BinOp.NE);
    }

    @Test
    @DisplayName("比较可连写：按左结合叠成一串（IF 嵌套写错时不至于解析成别的意思）")
    void comparisonChainsLeftAssociative() {
        Binary top = (Binary) parse("1 < 2 < 3");

        assertThat(top.op()).isEqualTo(BinOp.LT);
        assertThat(top.left()).isInstanceOf(Binary.class);
        assertThat(((Binary) top.left()).op()).isEqualTo(BinOp.LT);
    }

    @Test
    @DisplayName("减号既是二元也是取负：-{a} * 2 解析为 (-a) * 2，不是 -(a*2)")
    void unaryBindsBeforeMultiply() {
        Binary mul = (Binary) parse("-{a} * 2");

        assertThat(mul.op()).isEqualTo(BinOp.MUL);
        assertThat(mul.left()).isInstanceOf(Unary.class);
        assertThat(((Unary) mul.left()).op()).isEqualTo('-');
    }

    @Test
    @DisplayName("连续的加减乘除左结合：10 - 2 - 3 = (10-2)-3，不是 10-(2-3)")
    void arithmeticIsLeftAssociative() {
        Binary top = (Binary) parse("10 - 2 - 3");

        assertThat(top.op()).isEqualTo(BinOp.SUB);
        assertThat(((Binary) top.left()).op()).isEqualTo(BinOp.SUB);
    }

    @Test
    @DisplayName("括号可以套多层，空白随意：不影响结合方式")
    void toleratesSpacesAndNestedParens() {
        assertThat(((Num) parse("  ( ( 1 ) )  ")).value()).isEqualByComparingTo("1");
        assertThat(((Binary) parse("1+2*3")).op()).isEqualTo(BinOp.ADD);
    }

    // ---------- 函数 ----------

    @Test
    @DisplayName("函数名统一转大写：业务方写 round 不该被拒；参数顺序原样保留")
    void parsesCalls() {
        Call call = (Call) parse("round({a} / 3, 2)");

        assertThat(call.name()).isEqualTo("ROUND");
        assertThat(call.args()).hasSize(2);
        assertThat(call.args().get(1)).isEqualTo(new Num(new java.math.BigDecimal("2")));
    }

    @Test
    @DisplayName("零参函数与空括号：NOW() 与 SUM( ) 都要能解析（前者是常态写法）")
    void parsesEmptyArgLists() {
        assertThat(((Call) parse("NOW()")).args()).isEmpty();
        assertThat(((Call) parse("SUM( )")).args()).isEmpty();
    }

    @Test
    @DisplayName("函数嵌套：IF 里再套 DAYS，参数边界靠逗号与外层右括号区分")
    void parsesNestedCalls() {
        Call outer = (Call) parse("IF(DAYS({开始}, {完成}) > 3, 1, 0)");

        assertThat(outer.name()).isEqualTo("IF");
        assertThat(outer.args()).hasSize(3);
        assertThat(outer.args().get(0)).isInstanceOf(Binary.class);
        assertThat(((Binary) outer.args().get(0)).left()).isInstanceOf(Call.class);
    }

    @Test
    @DisplayName("标识符可以下划线开头：自定义列名走这套时不会被词法挡住")
    void identifiersMayStartWithUnderscore() {
        assertThat(((Call) parse("_fn(1)")).name()).isEqualTo("_FN");
    }

    // ---------- 错误分支 ----------

    @Test
    @DisplayName("表达式未结束：算完一段还剩字符就报，位置指向剩下的第一个字符")
    void rejectsTrailingGarbage() {
        assertSyntaxError("1 2", "表达式未结束", "「2」");
        assertSyntaxError("1 + 2)", "表达式未结束");
    }

    @Test
    @DisplayName("无法识别的字符：报出是哪一个，别只说「语法错误」")
    void rejectsUnknownCharacter() {
        assertSyntaxError("#1", "无法识别的字符", "「#」");
        // 同一个字符出现在「已有左操作数之后」时，先落到「表达式未结束」这道检查上：
        // 解析到 1 就收工，回头发现还剩「#」。两者都指向同一位置，文案不同而已。
        assertSyntaxError("1 # 2", "表达式未结束", "「#」");
    }

    @Test
    @DisplayName("少右括号 / 少操作数：分别报清，位置指向末尾")
    void rejectsMissingParenAndOperand() {
        assertSyntaxError("(1 + 2", "缺少「)」", "表达式末尾");
        assertSyntaxError("1 +", "缺少操作数");
        assertSyntaxError("(1 + 2) *", "缺少操作数");
    }

    @Test
    @DisplayName("单独的 ! ：有左操作数时当场报错（留到求值期只会变成一句含糊的「不支持的运算」）")
    void rejectsLoneBang() {
        assertSyntaxError("1 ! 2", "'!' 后应为 '='");
        // 开头就写 ! 时，连左操作数都没有：报的是「无法识别的字符」，不是「后面的 = 呢」
        assertSyntaxError("!1", "无法识别的字符");
    }

    @Test
    @DisplayName("空表达式与纯空白：保存就被拒，不能当成「算出 0」")
    void rejectsBlank() {
        assertSyntaxError("   ", "表达式为空");
        assertThatThrownBy(() -> parse(null))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).renderMessage())
                .contains("表达式为空"));
    }

    @Test
    @DisplayName("错误码统一 E30502：前端按码区分「公式语法错」与其他保存失败")
    void allSyntaxErrorsShareCode() {
        for (String bad : new String[] {"1 2", "#1", "{a", "{}", "1.", "(1+2", "1 +", "1 ! 2"}) {
            assertSyntaxError(bad);
        }
    }
}
