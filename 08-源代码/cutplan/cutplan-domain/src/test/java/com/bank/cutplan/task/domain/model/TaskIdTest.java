package com.bank.cutplan.task.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class TaskIdTest {

    @Nested
    @DisplayName("构造与格式校验")
    class Construction {

        @Test
        void 六位数字可构造() {
            assertThat(TaskId.of("000123").value()).isEqualTo("000123");
            assertThat(TaskId.of("999999").value()).isEqualTo("999999");
        }

        @Test
        void 前导零保留() {
            assertThat(TaskId.ofSequence(7).value()).isEqualTo("000007");
        }

        @Test
        void 非六位被拒() {
            assertThatThrownBy(() -> TaskId.of("12345"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30101);
        }

        @Test
        void 含字母被拒() {
            assertThatThrownBy(() -> TaskId.of("A00001"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30101);
        }

        @Test
        void 含空格被拒() {
            assertThatThrownBy(() -> TaskId.of(" 00001"))
                .isInstanceOf(BusinessException.class);
        }

        @Test
        void null被拒() {
            assertThatThrownBy(() -> TaskId.of(null))
                .isInstanceOf(BusinessException.class);
        }
    }

    @Nested
    @DisplayName("序列边界")
    class SequenceBoundary {

        @Test
        void 序列1合法() {
            assertThat(TaskId.ofSequence(1).value()).isEqualTo("000001");
        }

        @Test
        void 序列999999合法() {
            assertThat(TaskId.ofSequence(999_999).value()).isEqualTo("999999");
        }

        @Test
        void 序列0被拒() {
            assertThatThrownBy(() -> TaskId.ofSequence(0))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30102);
        }

        @Test
        void 序列超上限被拒() {
            assertThatThrownBy(() -> TaskId.ofSequence(1_000_000))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30102);
        }
    }

    @Nested
    @DisplayName("值语义")
    class ValueSemantics {

        @Test
        void 相同值相等且哈希一致() {
            assertThat(TaskId.of("000001")).isEqualTo(TaskId.of("000001"));
            assertThat(TaskId.of("000001").hashCode()).isEqualTo(TaskId.of("000001").hashCode());
        }

        @Test
        void 排序按字典序即数值序() {
            assertThat(TaskId.of("000002")).isGreaterThan(TaskId.of("000001"));
            assertThat(TaskId.of("000010")).isGreaterThan(TaskId.of("000009"));
        }

        @Test
        void 回读序列值() {
            assertThat(TaskId.of("000042").asSequence()).isEqualTo(42L);
        }
    }

    @Test
    @DisplayName("判等与打印：同值相等 hash 一致，toString 就是编号本身（导出与日志直接可读）")
    void 判等与打印() {
        TaskId a = TaskId.of("000123");
        TaskId b = TaskId.ofSequence(123);

        assertThat(a.equals(a)).isTrue();
        assertThat(a.equals(null)).isFalse();
        assertThat(a.equals("000123")).isFalse();
        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
        assertThat(a.toString()).isEqualTo("000123");
        assertThat(a.asSequence()).isEqualTo(123L);
        // 比较按字符串：六位定长，字典序与数值序一致
        assertThat(TaskId.of("000002")).isLessThan(TaskId.of("000010"));
    }
}
