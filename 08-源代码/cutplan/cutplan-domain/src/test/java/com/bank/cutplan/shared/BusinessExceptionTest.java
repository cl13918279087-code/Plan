package com.bank.cutplan.shared;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 业务异常（错误码回显的唯一渲染点）。
 *
 * <p>三条容易出事的语义：
 *
 * <ul>
 *   <li>{@code getMessage()} 返回的是**模板**（如 {@code 公式存在循环引用：{0}}），
 *       用户看到的是 {@code renderMessage()} 的结果——写断言时用错会把「模板没渲染」
 *       误判成缺陷（切片 21 已踩过一次）；</li>
 *   <li>{@code args} 与 {@code args()} 都要防御性拷贝：异常可能在多线程里被读取，
 *       调用方事后改数组不该影响已抛出的异常；</li>
 *   <li>{@code withData} 是链式挂载，只用于 409 冲突这类需要回传结构化上下文的场景。</li>
 * </ul>
 */
@DisplayName("BusinessException")
class BusinessExceptionTest {

    @Test
    @DisplayName("消息是模板，renderMessage 才做占位替换")
    void messageIsTemplateAndRenderSubstitutes() {
        BusinessException e = new BusinessException(ErrorCode.E30223, "任务 12");

        assertThat(e.code()).isEqualTo(ErrorCode.E30223);
        assertThat(e.getMessage()).isEqualTo(ErrorCode.E30223.message());
        assertThat(e.getLocalizedMessage()).isEqualTo(ErrorCode.E30223.message());
        assertThat(e.renderMessage()).isEqualTo(ErrorCode.E30223.message().replace("{0}", "任务 12"));
        assertThat(e.renderMessage()).doesNotContain("{0}");
    }

    @Test
    @DisplayName("不传参数：args 归一成空数组，renderMessage 保留模板原样（含未替换的占位）")
    void noArgsLeavesPlaceholder() {
        BusinessException e = new BusinessException(ErrorCode.E30223);

        assertThat(e.args()).isEmpty();
        assertThat(e.renderMessage()).isEqualTo(ErrorCode.E30223.message());
    }

    @Test
    @DisplayName("显式传 null 作为参数数组：归一成空数组而不是 NPE")
    void nullArgsArrayIsNormalized() {
        BusinessException e = new BusinessException(ErrorCode.E30223, (Object[]) null);

        assertThat(e.args()).isEmpty();
    }

    @Test
    @DisplayName("多个参数按传入顺序保存：{0} 取第一个，其余留给日志排查")
    void multipleArgsKeepOrder() {
        BusinessException e = new BusinessException(ErrorCode.E30223, "甲", "乙");

        assertThat(e.args()).containsExactly("甲", "乙");
        assertThat(e.renderMessage()).contains("甲");
    }

    @Test
    @DisplayName("带 cause 的构造：cause 保留，code 与 args 正常")
    void causeConstructorKeepsCause() {
        IllegalStateException cause = new IllegalStateException("底层炸了");
        BusinessException e = new BusinessException(ErrorCode.E30223, cause, "任务 12");

        assertThat(e.getCause()).isSameAs(cause);
        assertThat(e.code()).isEqualTo(ErrorCode.E30223);
        assertThat(e.renderMessage()).contains("任务 12");
    }

    @Test
    @DisplayName("带 cause 且 params 为 null：同样归一成空数组")
    void causeConstructorWithNullArgs() {
        BusinessException e = new BusinessException(ErrorCode.E30223,
            new IllegalStateException("x"), (Object[]) null);

        assertThat(e.args()).isEmpty();
    }

    @Test
    @DisplayName("args() 返回拷贝：调用方改返回值不影响异常内部")
    void argsAreDefensivelyCopied() {
        Object[] source = {"任务 12"};
        BusinessException e = new BusinessException(ErrorCode.E30223, source);
        source[0] = "被改掉了";

        Object[] first = e.args();
        first[0] = "又被改掉了";

        assertThat(e.args()).containsExactly("任务 12");
        assertThat(e.renderMessage()).contains("任务 12");
    }

    @Test
    @DisplayName("data 默认 null；withData 链式挂载后可读回，且返回自身便于连写")
    void withDataIsChainable() {
        BusinessException e = new BusinessException(ErrorCode.E30223, "任务 12");

        assertThat(e.data()).isNull();
        BusinessException same = e.withData(java.util.Map.of("currentVersion", 7));

        assertThat(same).isSameAs(e);
        assertThat(e.data()).isEqualTo(java.util.Map.of("currentVersion", 7));
    }
}
