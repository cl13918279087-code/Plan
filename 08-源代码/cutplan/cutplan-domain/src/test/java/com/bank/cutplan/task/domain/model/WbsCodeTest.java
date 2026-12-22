package com.bank.cutplan.task.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class WbsCodeTest {

    @Test
    void 解析与层级() {
        WbsCode c = WbsCode.of("1.2.3");
        assertThat(c.value()).isEqualTo("1.2.3");
        assertThat(c.level()).isEqualTo(3);
    }

    @Test
    void 非法段被拒() {
        assertThatThrownBy(() -> WbsCode.of("1..3"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30223);
    }

    @Test
    void 零段被拒() {
        assertThatThrownBy(() -> WbsCode.of("0.1"))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    void 前导零段被拒() {
        assertThatThrownBy(() -> WbsCode.of("01"))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    void 空值被拒() {
        assertThatThrownBy(() -> WbsCode.of(""))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    void 子节点拼接() {
        assertThat(WbsCode.of("1.2").child(3).value()).isEqualTo("1.2.3");
    }

    @Test
    void 子节点序号非法被拒() {
        assertThatThrownBy(() -> WbsCode.of("1").child(0))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30224);
    }

    @Test
    void 超过八层被拒() {
        WbsCode deep = WbsCode.of("1.1.1.1.1.1.1.1");
        assertThatThrownBy(() -> deep.child(1))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30202);
    }

    @Test
    void 祖先判定() {
        WbsCode parent = WbsCode.of("1.2");
        assertThat(parent.isAncestorOf(WbsCode.of("1.2.3"))).isTrue();
        assertThat(parent.isAncestorOf(WbsCode.of("1.2.3.4"))).isTrue();
        assertThat(parent.isAncestorOf(WbsCode.of("1.2"))).isFalse();
        assertThat(parent.isAncestorOf(WbsCode.of("1.20"))).isFalse();
    }

    @Test
    void 前缀防误匹配() {
        assertThat(WbsCode.of("1.2").prefix()).isEqualTo("1.2.");
    }

    @Test
    void 父节点() {
        assertThat(WbsCode.of("1.2.3").parent().value()).isEqualTo("1.2");
        assertThat(WbsCode.of("1").parent()).isNull();
    }

    @Test
    void 排序按数值段而非字符串() {
        assertThat(WbsCode.of("1.10")).isGreaterThan(WbsCode.of("1.9"));
        assertThat(WbsCode.of("2")).isGreaterThan(WbsCode.of("1.99"));
    }

    @Test
    @DisplayName("段里有非数字字符被拒：中文、字母、符号都不能混进编号")
    void 非数字段被拒() {
        for (String bad : new String[] {"1.二", "1.2a", "1.-2", "1.2 3", "1..2"}) {
            assertThatThrownBy(() -> WbsCode.of(bad))
                .as("输入：%s", bad)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30223);
        }
    }

    @Test
    @DisplayName("根节点序号必须为正：0 或负数会造出无法排序的门牌号")
    void 根节点序号被拒() {
        assertThatThrownBy(() -> WbsCode.root(0))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30224);
        assertThatThrownBy(() -> WbsCode.root(-1))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30224);
        assertThat(WbsCode.root(3).value()).isEqualTo("3");
        assertThat(WbsCode.root(3).level()).isEqualTo(1);
    }

    @Test
    @DisplayName("自身或祖先：同节点、真祖先为真；兄弟与后代为假")
    void 自身或祖先判定() {
        WbsCode parent = WbsCode.of("1.2");
        WbsCode child = WbsCode.of("1.2.3");

        assertThat(parent.isSelfOrAncestorOf(parent)).isTrue();
        assertThat(parent.isSelfOrAncestorOf(child)).isTrue();
        // 子节点不是父节点的祖先：方向不能反
        assertThat(child.isSelfOrAncestorOf(parent)).isFalse();
        // 兄弟节点互不为祖先
        assertThat(parent.isSelfOrAncestorOf(WbsCode.of("1.3"))).isFalse();
    }

    @Test
    @DisplayName("排序：前缀相同时短的在前（父节点先于子节点）")
    void 前缀相同时短的在前() {
        assertThat(WbsCode.of("1.2")).isLessThan(WbsCode.of("1.2.3"));
        // 段必须为正整数，0 段不是合法编号
        assertThat(WbsCode.of("1.2.10").compareTo(WbsCode.of("1.2.9"))).isPositive();
        // 完全相同的编号比较结果为 0，排序稳定
        assertThat(WbsCode.of("1.2").compareTo(WbsCode.of("1.2"))).isZero();
    }

    @Test
    @DisplayName("判等与打印：同值相等 hash 一致，toString 就是编号本身（日志里直接可读）")
    void 判等与打印() {
        WbsCode a = WbsCode.of("1.2.3");
        WbsCode b = WbsCode.of("1.2.3");

        assertThat(a.equals(a)).isTrue();
        assertThat(a.equals(null)).isFalse();
        assertThat(a.equals("1.2.3")).isFalse();
        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
        assertThat(a.toString()).isEqualTo("1.2.3");
        // 层级不同但字符串相同不可能出现：value 唯一决定 level
        assertThat(a.level()).isEqualTo(3);
    }
}
