package com.bank.cutplan.plan.domain.repository;

import com.bank.cutplan.plan.domain.PlanTemplate;
import java.util.List;
import java.util.Optional;

/**
 * 计划模板仓储（需求 4.22，S-20a）。
 *
 * <p>模板行写下即不可变：接口只提供「追加新版本」与「软删某一版本」，没有 update。
 * 这是「模板版本化、实例化即快照」在端口层的落点——如果这里有 update，
 * 已实例化计划所依据的那一版内容就会被原地改掉，版本号也就失去意义。
 */
public interface PlanTemplateRepository {

    Optional<PlanTemplate> findById(long id);

    Optional<PlanTemplate> findByKeyAndVersion(String templateKey, int version);

    /** 某模板的最新未删版本。 */
    Optional<PlanTemplate> findLatest(String templateKey);

    /** 每个 templateKey 只返回其最新未删版本，按 key 升序（模板列表页用）。 */
    List<PlanTemplate> listLatest();

    /** 同一 templateKey 的全部未删版本，按版本号降序（S-79 版本列表用；已软删版本不列出）。 */
    List<PlanTemplate> listByKey(String templateKey);

    /**
     * 下一个可用版本号（同一 templateKey 下，含已软删行取最大值 +1；无行时返回 1）。
     *
     * <p>含软删行是为了版本号永不复用：uk_plan_template_key_version 也覆盖软删行。
     */
    int nextVersion(String templateKey);

    /** 追加一行（版本号由调用方给出并已校验）；返回带主键的模板。 */
    PlanTemplate insert(PlanTemplate template, long operatorId);

    /** 软删指定版本（只置 deleted_at），返回影响行数。 */
    int softDelete(long id, long operatorId);
}
