package com.bank.cutplan.io.domain.model;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ClockSupport;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 字段映射配置（T-S4-01，设计 §5.9 三段式映射的第 1 段）。
 *
 * <p>映射把「Excel 单元格」和「业务字段」对上：
 * {@code C5 → task_id(TEXT)}。换模板只影响这一段，所以映射要能单独存、单独取、单独校验。
 *
 * <p><b>指纹绑定</b>：映射是针对某个具体模板版本配的，模板一改（指纹变了），
 * 原来记的单元格位置可能已经对不上号了。这时必须提示重新映射，而不是拿旧映射硬跑——
 * 硬跑的结果是导出的文件列错位，错误要到业务方打开文件才发现。
 * 所以映射里记下配它时的模板指纹，使用前先比对。
 */
public record MappingConfig(Long id, long templateId, String templateFingerprint,
                            List<CellMapping> cells, Instant createdAt, long createdBy) {

    public MappingConfig {
        // EI_EXPOSE_REP2：cells 直接存外部列表，调用方改原列表会改掉映射配置
        cells = cells == null ? List.of() : List.copyOf(cells);
    }

    /** 单元格引用格式。 */
    private static final Pattern CELL_REFERENCE = Pattern.compile("^[A-Z]{1,3}[0-9]{1,7}$");

    /** SHA-256 的十六进制长度。 */
    private static final int FINGERPRINT_LENGTH = 64;

    /**
     * 新建映射配置（还没有主键）。
     *
     * @param templateId         所属模板
     * @param templateFingerprint 配这份映射时的模板指纹
     * @param cells              单元格映射
     * @param createdBy          配置人
     */
    public static MappingConfig of(long templateId, String templateFingerprint,
                                   List<CellMapping> cells, long createdBy) {
        validate(templateFingerprint, cells);
        // 创建时间在这里取，而不是留给数据库默认值：仓储层的 insert 会显式写这一列，
        // 传 null 会把默认值覆盖成 null，撞上 NOT NULL 约束
        return new MappingConfig(null, templateId, templateFingerprint, List.copyOf(cells),
            ClockSupport.instant(), createdBy);
    }

    /**
     * 从存储还原。
     *
     * @param id                 主键
     * @param templateId         所属模板
     * @param templateFingerprint 配这份映射时的模板指纹
     * @param cells              单元格映射
     * @param createdAt          创建时间
     * @param createdBy          配置人
     */
    public static MappingConfig restore(Long id, long templateId, String templateFingerprint,
                                        List<CellMapping> cells, Instant createdAt, long createdBy) {
        validate(templateFingerprint, cells);
        return new MappingConfig(id, templateId, templateFingerprint, List.copyOf(cells),
            createdAt, createdBy);
    }

    private static void validate(String templateFingerprint, List<CellMapping> cells) {
        if (templateFingerprint == null || templateFingerprint.length() != FINGERPRINT_LENGTH
            || !templateFingerprint.matches("[0-9a-fA-F]+")) {
            throw new IllegalArgumentException("模板指纹必须是 64 位十六进制（SHA-256）");
        }
        if (cells == null || cells.isEmpty()) {
            throw new IllegalArgumentException("字段映射不能为空");
        }
        for (CellMapping cell : cells) {
            if (cell == null) {
                throw new IllegalArgumentException("字段映射项不能为空");
            }
            if (cell.cell() == null || !CELL_REFERENCE.matcher(cell.cell()).matches()) {
                throw new IllegalArgumentException("映射单元格格式不合法：" + cell.cell());
            }
            if (cell.field() == null || cell.field().isBlank()) {
                throw new IllegalArgumentException("映射字段不能为空");
            }
            Objects.requireNonNull(cell.type(), "映射字段类型不能为空");
        }
    }

    /** 这份映射是否仍然适用于当前模板。 */
    public boolean isApplicableTo(String currentFingerprint) {
        return templateFingerprint.equals(currentFingerprint);
    }

    /**
     * 校验映射是否仍适用于当前模板，不适用就抛业务异常提示重新映射。
     *
     * @param currentFingerprint 当前模板的指纹
     */
    public void requireApplicable(String currentFingerprint) {
        if (!isApplicableTo(currentFingerprint)) {
            throw new BusinessException(ErrorCode.E30607);
        }
    }

    /**
     * 一个单元格的映射。
     *
     * @param cell  单元格引用，如 {@code C5}
     * @param field 业务字段名，如 {@code task_id}
     * @param type  字段类型
     */
    public record CellMapping(String cell, String field, CellType type) {
    }
}
