package com.bank.cutplan.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.domain.shared.BusinessException;
import com.bank.cutplan.domain.shared.ErrorCode;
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
}
