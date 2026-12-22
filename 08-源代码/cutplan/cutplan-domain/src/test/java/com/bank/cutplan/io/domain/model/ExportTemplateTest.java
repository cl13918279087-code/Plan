package com.bank.cutplan.io.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导出模板（T-S4-01）。
 *
 * <p>重点是「模板被改过」这件事能被指纹认出来，以及锚点这类参数错了要当场拒绝，
 * 不能等到导出时才炸。
 */
class ExportTemplateTest {

    private static final String FINGERPRINT = "a".repeat(64);
    private static final Instant NOW = Instant.parse("2026-12-14T02:00:00Z");

    @Test
    @DisplayName("新建：主键为空，描述字段原样保留")
    void createKeepsDescriptor() {
        ExportTemplate template = ExportTemplate.create(descriptor(), created());

        assertThat(template.id()).isNull();
        assertThat(template.templateName()).isEqualTo("投产分时模板");
        assertThat(template.anchorCell()).isEqualTo("A5");
        assertThat(template.headerRow()).isEqualTo(4);
        assertThat(template.fingerprint()).isEqualTo(FINGERPRINT);
    }

    @Test
    @DisplayName("还原：主键回填")
    void restoreKeepsId() {
        ExportTemplate template = ExportTemplate.restore(7L, descriptor(), created());

        assertThat(template.id()).isEqualTo(7L);
    }

    @Test
    @DisplayName("锚点单元格格式非法时拒绝建模板")
    void illegalAnchorRejected() {
        ExportTemplate.Descriptor bad = new ExportTemplate.Descriptor("名称", 1024L, "bucket/t.xlsx",
            "a5", 4, FINGERPRINT);

        assertThatThrownBy(() -> ExportTemplate.create(bad, created()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("锚点");
    }

    @Test
    @DisplayName("表头行号小于 1 时拒绝建模板")
    void illegalHeaderRowRejected() {
        ExportTemplate.Descriptor bad = new ExportTemplate.Descriptor("名称", 1024L, "bucket/t.xlsx",
            "A5", 0, FINGERPRINT);

        assertThatThrownBy(() -> ExportTemplate.create(bad, created()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("表头行号");
    }

    @Test
    @DisplayName("指纹不是 64 位十六进制时拒绝建模板")
    void illegalFingerprintRejected() {
        ExportTemplate.Descriptor bad = new ExportTemplate.Descriptor("名称", 1024L, "bucket/t.xlsx",
            "A5", 4, "not-a-fingerprint");

        assertThatThrownBy(() -> ExportTemplate.create(bad, created()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("指纹");
    }

    @Test
    @DisplayName("模板名为空时拒绝建模板")
    void blankNameRejected() {
        ExportTemplate.Descriptor bad = new ExportTemplate.Descriptor(" ", 1024L, "bucket/t.xlsx",
            "A5", 4, FINGERPRINT);

        assertThatThrownBy(() -> ExportTemplate.create(bad, created()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("模板名称");
    }

    private static ExportTemplate.Descriptor descriptor() {
        return new ExportTemplate.Descriptor("投产分时模板", 1024L, "bucket/t.xlsx", "A5", 4,
            FINGERPRINT);
    }

    private static ExportTemplate.Created created() {
        return new ExportTemplate.Created(NOW, 1001L);
    }

    @Test
    @DisplayName("描述为 null：拒绝——模板没有描述就没有锚点与指纹，填数无处下手")
    void nullDescriptorRejected() {
        assertThatThrownBy(() -> ExportTemplate.create(null, created()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("模板描述");
    }

    @Test
    @DisplayName("访问器透传：所属计划为空表示全局模板，文件键供对象存储下载")
    void accessorsDelegate() {
        ExportTemplate global = ExportTemplate.create(
            new ExportTemplate.Descriptor("通用导出", null, "tpl/global.xlsx", "A5", 4, FINGERPRINT),
            created());
        ExportTemplate scoped = ExportTemplate.create(
            new ExportTemplate.Descriptor("本计划导出", 9L, "tpl/9.xlsx", "A5", 4, FINGERPRINT),
            created());

        // 全局模板 planId 为 null：导出时要按「全局」分支取默认模板，不能当成 0
        assertThat(global.planId()).isNull();
        assertThat(global.fileToken()).isEqualTo("tpl/global.xlsx");
        assertThat(scoped.planId()).isEqualTo(9L);
        assertThat(scoped.fileToken()).isEqualTo("tpl/9.xlsx");
    }

    @Test
    @DisplayName("找不到模板抛 E30608 且带主键：前端靠主键提示「模板可能已删除」")
    void notFoundCarriesId() {
        BusinessException error = ExportTemplate.notFound(42L);

        assertThat(error.code()).isEqualTo(ErrorCode.E30608);
        assertThat(error.renderMessage()).contains("42");
    }
}
