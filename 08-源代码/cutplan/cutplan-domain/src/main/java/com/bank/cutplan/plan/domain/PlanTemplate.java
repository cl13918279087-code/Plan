package com.bank.cutplan.plan.domain;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;

/**
 * 计划模板（需求 4.22，S-20a）。
 *
 * <p>模板是<b>版本化快照</b>：同一 {@code templateKey} 下每次修改追加一个 {@code version}，
 * 已写下的行不再变更。这样「改模板不影响已实例化的计划」不依赖引用计数——实例化时读到的
 * {@code structure} 就是当时那一版，实例化之后系统不再回读这一行。
 *
 * <p>{@code structure} 在领域层保持为 JSON 文本（本片只落存储与校验口径）：
 * 具体骨架（任务树/依赖/里程碑/默认日历/默认成员/公式列）的解析与实例化口径属 S-20b，
 * 在解析器落地前用类型化模型承载它只会造出一份无人使用的半成品结构。
 */
public final class PlanTemplate {

    /** 模板标识：字母数字下划线短横，最长 64（与 ck_plan_template_key 一致）。 */
    private static final String KEY_PATTERN = "[A-Za-z0-9_-]{1,64}";
    private static final int NAME_MAX = 200;
    private static final int REMARK_MAX = 1000;

    private final Long id;
    private final String templateKey;
    private final String templateName;
    private final int version;
    private final String structure;
    private final String remark;

    private PlanTemplate(Long id, String templateKey, String templateName, int version,
                        String structure, String remark) {
        this.id = id;
        this.templateKey = templateKey;
        this.templateName = templateName;
        this.version = version;
        this.structure = structure;
        this.remark = remark;
    }

    /**
     * 新建模板第一版（{@code version=1}）。
     *
     * @param structure 结构快照，必须是 JSON 对象文本
     */
    public static PlanTemplate create(String templateKey, String templateName,
                                      String structure, String remark) {
        return of(null, templateKey, templateName, 1, structure, remark);
    }

    /** 从持久化还原（版本号由库给出，不做自增推导）。 */
    public static PlanTemplate restore(long id, String templateKey, String templateName,
                                       int version, String structure, String remark) {
        return of(id, templateKey, templateName, version, structure, remark);
    }

    /**
     * 按给定版本号重建待写行（不依赖上一版实例）。
     *
     * <p>上一版可能已被软删（{@code findByKeyAndVersion} 只查未删行），而版本号按含软删行取
     * max+1，所以「拿上一版实例调 {@code nextVersion}」在软删后会找不到上一版——保存服务
     * 只能按库给出的版本号直接重建。版本号须不小于 1。
     */
    public static PlanTemplate versioned(String templateKey, String templateName, int version,
                                         String structure, String remark) {
        return of(null, templateKey, templateName, version, structure, remark);
    }

    /**
     * 在既有模板之上追加下一版：只带新名称/结构/备注，版本号由调用方按库内最大版本 +1 给出。
     *
     * <p>不做「基于上一版复制」的默认值合并：模板行是不可变快照，合并语义（缺省字段继承哪一版）
     * 属保存服务的职责，写在这里会让「哪一版继承自哪一版」无法从行本身读出。
     */
    public PlanTemplate nextVersion(String newName, String newStructure, String newRemark) {
        if (newStructure == null || newStructure.isBlank()) {
            throw new BusinessException(ErrorCode.E30509, "模板结构快照不能为空");
        }
        return of(null, templateKey, newName, version + 1, newStructure, newRemark);
    }

    private static PlanTemplate of(Long id, String templateKey, String templateName,
                                   int version, String structure, String remark) {
        if (templateKey == null || !templateKey.matches(KEY_PATTERN)) {
            throw new BusinessException(ErrorCode.E30509,
                "模板标识只能含字母数字下划线短横，最长 64");
        }
        if (templateName == null || templateName.isBlank()) {
            throw new BusinessException(ErrorCode.E30509, "模板名称不能为空");
        }
        if (templateName.trim().length() > NAME_MAX) {
            throw new BusinessException(ErrorCode.E30509, "模板名称不能超过 200 字");
        }
        if (version < 1) {
            throw new BusinessException(ErrorCode.E30509, "模板版本号必须从 1 起");
        }
        String normalizedStructure = normalizeStructure(structure);
        if (remark != null && remark.length() > REMARK_MAX) {
            throw new BusinessException(ErrorCode.E30509, "模板备注不能超过 1000 字");
        }
        return new PlanTemplate(id, templateKey, templateName.trim(), version,
            normalizedStructure, remark);
    }

    /**
     * 结构快照只收 JSON 对象：数组/标量入库后 {@code ck_plan_template_structure} 会拒，
     * 但那时事务已经开过一轮；更要紧的是数组快照在实例化侧无法按字段取骨架，
     * 属于「存进去也读不出来」的形态，这里直接拦掉。
     */
    private static String normalizeStructure(String structure) {
        if (structure == null || structure.isBlank()) {
            throw new BusinessException(ErrorCode.E30509, "模板结构快照不能为空");
        }
        String trimmed = structure.trim();
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            throw new BusinessException(ErrorCode.E30509, "模板结构快照必须是 JSON 对象");
        }
        return trimmed;
    }

    public Long id() {
        return id;
    }

    public String templateKey() {
        return templateKey;
    }

    public String templateName() {
        return templateName;
    }

    public int version() {
        return version;
    }

    public String structure() {
        return structure;
    }

    public String remark() {
        return remark;
    }

    /** 返回 id 已由持久化回填的副本（insert 后回填，不改原实例的可变状态）。 */
    public PlanTemplate withId(long persistedId) {
        return new PlanTemplate(persistedId, templateKey, templateName, version,
            structure, remark);
    }
}
