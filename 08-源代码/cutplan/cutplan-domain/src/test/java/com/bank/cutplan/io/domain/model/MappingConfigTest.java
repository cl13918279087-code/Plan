package com.bank.cutplan.io.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 字段映射配置（T-S4-01）。
 *
 * <p>核心是「模板改了要提示重新映射」这条验收：映射绑定了配置时的模板指纹，
 * 模板指纹一变，映射立刻判定为不适用并抛 E30607，
 * 而不是拿旧映射硬跑——硬跑出来的文件是列错位的，错误要到业务方打开文件才看得见。
 */
class MappingConfigTest {

    private static final String FINGERPRINT = "b".repeat(64);
    private static final String OTHER_FINGERPRINT = "c".repeat(64);

    @Test
    @DisplayName("指纹一致：映射可用")
    void applicableWhenFingerprintMatches() {
        MappingConfig config = config(FINGERPRINT);

        assertThat(config.isApplicableTo(FINGERPRINT)).isTrue();
        assertThatCode(() -> config.requireApplicable(FINGERPRINT)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("模板指纹变了：提示重新映射（E30607）")
    void notApplicableWhenTemplateChanged() {
        MappingConfig config = config(FINGERPRINT);

        assertThat(config.isApplicableTo(OTHER_FINGERPRINT)).isFalse();
        assertThatThrownBy(() -> config.requireApplicable(OTHER_FINGERPRINT))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).code())
            .isEqualTo(ErrorCode.E30607);
    }

    @Test
    @DisplayName("单元格映射不能为空")
    void emptyCellsRejected() {
        assertThatThrownBy(() -> MappingConfig.of(1L, FINGERPRINT, List.of(), 1001L))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("字段映射");
    }

    @Test
    @DisplayName("映射单元格格式非法时拒绝")
    void illegalCellRejected() {
        List<MappingConfig.CellMapping> cells = List.of(
            new MappingConfig.CellMapping("c5", "task_id", CellType.TEXT));

        assertThatThrownBy(() -> MappingConfig.of(1L, FINGERPRINT, cells, 1001L))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("映射单元格");
    }

    @Test
    @DisplayName("映射字段为空时拒绝")
    void blankFieldRejected() {
        List<MappingConfig.CellMapping> cells = List.of(
            new MappingConfig.CellMapping("C5", " ", CellType.TEXT));

        assertThatThrownBy(() -> MappingConfig.of(1L, FINGERPRINT, cells, 1001L))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("映射字段");
    }

    @Test
    @DisplayName("映射里的字段类型原样保留（编号必须是文本，否则 000123 变 123）")
    void cellTypeKept() {
        MappingConfig config = config(FINGERPRINT);

        assertThat(config.cells()).hasSize(2);
        assertThat(config.cells().get(0).type()).isEqualTo(CellType.TEXT);
        assertThat(config.cells().get(1).type()).isEqualTo(CellType.DATE);
    }

    private static MappingConfig config(String fingerprint) {
        return MappingConfig.of(1L, fingerprint, List.of(
            new MappingConfig.CellMapping("C5", "task_id", CellType.TEXT),
            new MappingConfig.CellMapping("D5", "plan_start", CellType.DATE)), 1001L);
    }
}
