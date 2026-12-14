package com.bank.cutplan.io.domain.model;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Instant;
import java.util.regex.Pattern;

/**
 * 导出模板（T-S4-01，设计 §5.9 / §6.4）。
 *
 * <p>模板是「用户给的那份 Excel 骨架」：里面已经画好了表头、样式、合并单元格与公式，
 * 系统只负责往指定位置填数据。所以模板本身要记住三件事：
 * <ol>
 *   <li>{@code anchorCell} —— 数据从哪一格开始填（如 A5）</li>
 *   <li>{@code headerRow} —— 表头在第几行（导入时按它定位表头）</li>
 *   <li>{@code fingerprint} —— 模板内容的 SHA-256，变了就说明用户改过模板，
 *       原来的字段映射不再可信，必须提示重新映射（验收点）</li>
 * </ol>
 *
 * <p>参数拆成三段是为了绕开 Checkstyle 的参数上限（最多 7 个），
 * 同时也是真的分层：描述（模板长什么样）、审计信息（谁在什么时候建的）、
 * 标识（库里的主键）是三件不同的事。
 */
public record ExportTemplate(Long id, Descriptor descriptor, Created created) {

    /** 单元格引用格式，如 {@code A5}、{@code BC12}。 */
    private static final Pattern CELL_REFERENCE = Pattern.compile("^[A-Z]{1,3}[0-9]{1,7}$");

    /** SHA-256 的十六进制长度。 */
    private static final int FINGERPRINT_LENGTH = 64;

    /**
     * 新建模板（还没有主键）。
     *
     * @param descriptor 模板描述
     * @param created    创建信息
     */
    public static ExportTemplate create(Descriptor descriptor, Created created) {
        validate(descriptor);
        return new ExportTemplate(null, descriptor, created);
    }

    /**
     * 从存储还原（主键已存在）。
     *
     * @param id         主键
     * @param descriptor 模板描述
     * @param created    创建信息
     */
    public static ExportTemplate restore(Long id, Descriptor descriptor, Created created) {
        validate(descriptor);
        return new ExportTemplate(id, descriptor, created);
    }

    private static void validate(Descriptor descriptor) {
        if (descriptor == null) {
            throw new IllegalArgumentException("模板描述不能为空");
        }
        if (descriptor.templateName() == null || descriptor.templateName().isBlank()) {
            throw new IllegalArgumentException("模板名称不能为空");
        }
        if (descriptor.anchorCell() == null || !CELL_REFERENCE.matcher(descriptor.anchorCell()).matches()) {
            throw new IllegalArgumentException("锚点单元格格式不合法：" + descriptor.anchorCell());
        }
        if (descriptor.headerRow() < 1) {
            throw new IllegalArgumentException("表头行号必须大于 0：" + descriptor.headerRow());
        }
        String fingerprint = descriptor.fingerprint();
        if (fingerprint == null || fingerprint.length() != FINGERPRINT_LENGTH
            || !fingerprint.matches("[0-9a-fA-F]+")) {
            throw new IllegalArgumentException("模板指纹必须是 64 位十六进制（SHA-256）");
        }
    }

    /** 模板名称。 */
    public String templateName() {
        return descriptor.templateName();
    }

    /** 所属计划；为空表示全局模板。 */
    public Long planId() {
        return descriptor.planId();
    }

    /** 模板文件在对象存储里的键。 */
    public String fileToken() {
        return descriptor.fileToken();
    }

    /** 数据填充起始单元格。 */
    public String anchorCell() {
        return descriptor.anchorCell();
    }

    /** 表头所在行号。 */
    public int headerRow() {
        return descriptor.headerRow();
    }

    /** 模板内容指纹（SHA-256）。 */
    public String fingerprint() {
        return descriptor.fingerprint();
    }

    /**
     * 模板描述。
     *
     * @param templateName 模板名称
     * @param planId      所属计划；null 表示全局模板
     * @param fileToken   对象存储键
     * @param anchorCell  数据起始单元格
     * @param headerRow   表头行号
     * @param fingerprint 内容指纹
     */
    public record Descriptor(String templateName, Long planId, String fileToken, String anchorCell,
                             int headerRow, String fingerprint) {
    }

    /**
     * 创建信息。
     *
     * @param at 创建时间
     * @param by 创建人
     */
    public record Created(Instant at, long by) {
    }

    /** 找不到模板时抛的业务异常。 */
    public static BusinessException notFound(long id) {
        return new BusinessException(ErrorCode.E30608, String.valueOf(id));
    }
}
