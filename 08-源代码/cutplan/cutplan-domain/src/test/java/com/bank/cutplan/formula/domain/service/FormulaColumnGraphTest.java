package com.bank.cutplan.formula.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.bank.cutplan.formula.domain.model.FormulaAst;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 公式列依赖图与环检测（T-S5-02）。
 *
 * <p>在保存配置时查环，运行时不再查：公式列之间的引用是配置而不是数据，
 * 配置期拒掉之后结论永远不变，运行时对每个任务每列重复检测纯属浪费。
 *
 * <p>因此这里的断言就是「配置能不能存下去」的判据：
 * 成环必须报错，**且错误信息要带出环上的列名**——只说「有循环引用」，
 * 业务方在几十个自定义列里无从下手。
 */
@DisplayName("FormulaColumnGraph")
class FormulaColumnGraphTest {

    private static Map<String, FormulaAst> columns(String... keyAndExpr) {
        Map<String, FormulaAst> map = new LinkedHashMap<>();
        for (int i = 0; i < keyAndExpr.length; i += 2) {
            map.put(keyAndExpr[i], FormulaParser.parse(keyAndExpr[i + 1]));
        }
        return map;
    }

    @Test
    @DisplayName("无依赖时按声明顺序返回：没有边的列不能被拓扑排成随机顺序")
    void independentColumnsKeepDeclarationOrder() {
        List<String> ordered = FormulaColumnGraph.order(columns(
            "a", "{min_duration} * 2",
            "b", "{min_duration} / 60",
            "c", "{progress} + 1"));

        assertThat(ordered).containsExactly("a", "b", "c");
    }

    @Test
    @DisplayName("被依赖的列排在前面：链式引用按依赖顺序求值")
    void dependenciesComeFirst() {
        // c 用 b，b 用 a：正确顺序必须是 a → b → c
        List<String> ordered = FormulaColumnGraph.order(columns(
            "c", "{b} + 1",
            "b", "{a} * 2",
            "a", "{min_duration} + 1"));

        assertThat(ordered).containsExactly("a", "b", "c");
    }

    @Test
    @DisplayName("引用基础字段不参与拓扑：否则每列都汇聚到同一个字段，图上一堆无意义节点")
    void baseFieldsDoNotCreateEdges() {
        List<String> ordered = FormulaColumnGraph.order(columns(
            "a", "{min_duration} + {progress}",
            "b", "{progress} * 2"));

        assertThat(ordered).containsExactly("a", "b");
    }

    @Test
    @DisplayName("空配置返回空序列，不报错")
    void emptyColumns() {
        assertThat(FormulaColumnGraph.order(Map.of())).isEmpty();
    }

    @Test
    @DisplayName("两列互引成环：报 E30503，且信息里必须带出环上的列名")
    void mutualCycleReportsColumnNames() {
        BusinessException ex = catchThrowableOfType(
            () -> FormulaColumnGraph.order(columns(
                "a", "{b} + 1",
                "b", "{a} + 1")),
            BusinessException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.code()).isEqualTo(ErrorCode.E30503);
        // 占位符由 renderMessage() 渲染，getMessage() 只是模板
        assertThat(ex.renderMessage()).contains("a").contains("b").contains("→");
    }

    @Test
    @DisplayName("自引用也算环：列 a 的公式里引用 a 自己")
    void selfReferenceIsCycle() {
        BusinessException ex = catchThrowableOfType(
            () -> FormulaColumnGraph.order(columns("a", "{a} + 1")),
            BusinessException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.code()).isEqualTo(ErrorCode.E30503);
        assertThat(ex.renderMessage()).contains("a");
    }

    @Test
    @DisplayName("三列成环也能指出回路，不在环上的列不误报")
    void threeColumnCycle() {
        BusinessException ex = catchThrowableOfType(
            () -> FormulaColumnGraph.order(columns(
                "a", "{b} + 1",
                "b", "{c} + 1",
                "c", "{a} + 1",
                "d", "{min_duration} * 2")),
            BusinessException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.renderMessage())
            .contains("a").contains("b").contains("c")
            // d 不在环上，不该被列进回路
            .doesNotContain("d");
    }

    @Test
    @DisplayName("收集引用字段：五种 AST 节点（字段/二元/一元/函数嵌套）都要遍历到")
    void referencedFieldsTraversesAllNodes() {
        FormulaAst ast = FormulaParser.parse("ROUND(-({a} + {b}) * 2, 0) + {c}");

        assertThat(FormulaColumnGraph.referencedFields(ast))
            .containsExactlyInAnyOrder("a", "b", "c");
    }

    @Test
    @DisplayName("收集引用字段保持首次出现顺序且去重：校验提示按公式书写顺序给")
    void referencedFieldsAreOrderedAndDistinct() {
        FormulaAst ast = FormulaParser.parse("{b} + {a} + {b}");

        assertThat(FormulaColumnGraph.referencedFields(ast)).containsExactly("b", "a");
    }

    @Test
    @DisplayName("纯字面量公式没有引用字段")
    void literalHasNoReferences() {
        assertThat(FormulaColumnGraph.referencedFields(FormulaParser.parse("1 + 2 * 3")))
            .isEmpty();
    }
}
