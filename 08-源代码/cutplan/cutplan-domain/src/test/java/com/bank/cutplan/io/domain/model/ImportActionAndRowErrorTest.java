package com.bank.cutplan.io.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导入动作与行错误（T-S4-04）。
 *
 * <p>{@code ImportAction} 四个值直接决定「这一行落库时干什么」：CREATE 插入、UPDATE 更新、
 * IGNORE 跳过、DELETE 物理删除。**默认值一旦偏向 DELETE**，一次下拉选错就是删数据，
 * 所以这里钉住枚举集合与顺序，防止有人插一个默认值到前面。
 *
 * <p>{@code ImportRowError} 的三个字段都要能指出「第几行第几列错在哪」——
 * 业务方拿到「导入有错」这句话是没法处理的。
 */
@DisplayName("导入动作与行错误")
class ImportActionAndRowErrorTest {

    @Test
    @DisplayName("四个动作齐全且顺序固定：CREATE/UPDATE/IGNORE/DELETE")
    void importActionsAreComplete() {
        assertThat(ImportAction.values()).hasSize(4)
            .containsExactly(ImportAction.CREATE, ImportAction.UPDATE, ImportAction.IGNORE,
                ImportAction.DELETE);
        // 首个值常被当成默认值：默认必须是 CREATE，不能是 DELETE
        assertThat(ImportAction.values()[0]).isEqualTo(ImportAction.CREATE);
    }

    @Test
    @DisplayName("行错误：行号从 1 起，0 或负数被拒（与 Excel 行号对齐）")
    void rowErrorRequiresRowNoFromOne() {
        assertThatThrownBy(() -> new ImportRowError(0, "工期", "不是数字"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("行号");
        assertThatThrownBy(() -> new ImportRowError(-1, "工期", "不是数字"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("行号");
    }

    @Test
    @DisplayName("行错误：列名必须能指出来（null 或空白都不行），否则用户不知道改哪一列")
    void rowErrorRequiresColumn() {
        assertThatThrownBy(() -> new ImportRowError(12, null, "不是数字"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("列名");
        assertThatThrownBy(() -> new ImportRowError(12, "  ", "不是数字"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("列名");
    }

    @Test
    @DisplayName("行错误：说明不能为空——只有行号列号没有原因，等于没报")
    void rowErrorRequiresMessage() {
        assertThatThrownBy(() -> new ImportRowError(12, "工期", null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("说明");
        assertThatThrownBy(() -> new ImportRowError(12, "工期", " "))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("说明");
    }

    @Test
    @DisplayName("行错误正常构造：三个要素原样带回，按值判等")
    void rowErrorConstructs() {
        ImportRowError error = new ImportRowError(12, "工期", "不是数字");

        assertThat(error.row()).isEqualTo(12);
        assertThat(error.column()).isEqualTo("工期");
        assertThat(error.message()).isEqualTo("不是数字");
        assertThat(error).isEqualTo(new ImportRowError(12, "工期", "不是数字"));
    }
}