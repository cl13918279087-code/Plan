package com.bank.cutplan.application.plan;

import com.bank.cutplan.meta.domain.model.CustomField;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.PlanRole;
import com.bank.cutplan.plan.domain.PlanTemplate;
import com.bank.cutplan.plan.domain.TemplateStructure;
import com.bank.cutplan.plan.domain.TemplateStructureCodec;
import com.bank.cutplan.plan.domain.repository.PlanTemplateRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

/**
 * 计划模板服务（需求 4.22，S-20b2）。
 *
 * <p>只做两件事：从计划现状<b>导出骨架</b>、把骨架<b>存成新版本</b>。
 * <ul>
 *   <li><b>导出</b>：只取「换窗口还能复用」的部分（任务树/依赖/默认日历规则，见
 *       {@link TemplateStructure}）与自定义字段定义一并带出（S-20b2b/S-20b2c）；
 *       成员<b>不</b>带出（G-83-1 / S-88：模板全局只读，带成员等于扩散他人计划的人员与可见范围）；
 *       绝<b>不</b>把计划时间、截止/实际时间、基线与审计带进模板，
 *       否则套用到新窗口只会得到「时间全错但看不出错」的计划。</li>
 *   <li><b>保存</b>：版本号一律取库内 max+1（含软删行），不信任调用方给的版本号；
 *       并发保存撞 {@code uk_plan_template_key_version} 译成 {@code E30509}，
 *       不让唯一约束异常变成 500。</li>
 * </ul>
 *
 * <p>刻意不提供「修改版本」：模板行写下即不可变（仓储无 update）。
 */
public class PlanTemplateService {

    private static final Logger log = LoggerFactory.getLogger(PlanTemplateService.class);

    /**
     * 模板列表行（S-20c1）：标识/名称/版本/备注 + 骨架解析出的任务数与依赖数。
     *
     * <p>{@code readable}/{@code corruptReason}（G-95-1，S-106）：存量骨架损坏的行不再把
     * 整个列表翻成 400，而是照常列出并标 {@code readable=false}——否则一个坏版本会让
     * 向导首屏对<b>所有</b>模板都建不出计划，而且前端连置灰都无处表达。
     * 坏行的任务数/依赖数一律报 0（不猜），真实原因写在 {@code corruptReason}。
     */
    public record TemplateSummary(String templateKey, String templateName, int version,
                                  String remark, int taskCount, int dependencyCount,
                                  boolean readable, String corruptReason) {

        /** 骨架可读的兼容构造（S-106 之前的口径）。 */
        public TemplateSummary(String templateKey, String templateName, int version,
                               String remark, int taskCount, int dependencyCount) {
            this(templateKey, templateName, version, remark, taskCount, dependencyCount,
                true, null);
        }
    }

    /** 「把计划存为模板」的结果（S-79）：新落一版的主键、标识/名称与版本号。 */
    public record SavedVersion(long id, String templateKey, String templateName, int version) {
    }

    private final TemplateSources sources;
    private final PlanTemplateRepository templateRepository;
    private final TemplateStructureCodec codec;

    public PlanTemplateService(TemplateSources sources, PlanTemplateRepository templateRepository,
                               TemplateStructureCodec codec) {
        this.sources = Objects.requireNonNull(sources, "sources");
        this.templateRepository = Objects.requireNonNull(templateRepository, "templateRepository");
        this.codec = Objects.requireNonNull(codec, "codec");
    }

    /**
     * 导出计划骨架 JSON（供「存为模板」或前端预览）。
     *
     * <p>默认日历取计划自身的 {@code calendarId}；计划没挂日历（{@code calendarId} 为空）或
     * 日历已删时骨架里不带日历，而不是随便挑同计划的另一本日历——挑错日历会让套用出的
     * 计划工期整段偏移。
     *
     * @throws BusinessException 计划不存在（{@code E20002}）或骨架不含任何任务（{@code E30509}）
     */
    public String exportStructure(long planId) {
        Plan plan = sources.plans().findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        List<Task> tasks = sources.tasks().findByPlan(planId);
        List<Dependency> dependencies = sources.dependencies().findByPlan(planId);
        List<CustomField> fields = sources.fields().listByPlan(planId);
        PlanCalendar calendar = defaultCalendar(plan);
        // 成员一律不入模板（G-83-1 / S-88，陈黎 2026-12-31 17:21 定）：模板库跨项目全局只读，
        // 骨架里带成员 userId/dataScope 等于把某一计划的人员与可见范围复制到别的项目。
        // 骨架只留任务结构（任务树/工期/依赖/日历规则/自定义字段定义）。
        return codec.write(TemplateStructure.of(tasks, dependencies, calendar, List.of(), fields));
    }

    /**
     * 模板列表：每个 templateKey 取最新未删版本，按 key 升序（S-20c1，模板列表页用）。
     *
     * <p>任务数/依赖数从骨架 JSON 解析后现算，不落库（模板行不可变，冗余计数列只会
     * 在将来换格式时变成第二份真相）。每行都走 {@link TemplateStructureCodec#read} 并
     * 校验：<b>单行骨架损坏只降级该行</b>（{@code readable=false} + 点名模板与版本号的
     * {@code corruptReason} + 一条 WARN），不再整条流抛 {@code E30509}。
     * 早前口径是整表 400（「已存骨架损坏必须报错，不能让列表显示 0 个任务」），
     * 但那会把失败半径从「这一版」放大到「向导首屏全部模板」，且被最新版掩住的坏老版本
     * 在列表里看不见、点版本列表才炸（G-95-1 / 陈黎口径，S-106）。
     */
    public List<TemplateSummary> listLatest() {
        return templateRepository.listLatest().stream().map(this::summarize).toList();
    }

    private TemplateSummary summarize(PlanTemplate template) {
        TemplateStructure structure;
        try {
            structure = codec.read(template.structure());
        } catch (BusinessException e) {
            // 存量腐坏数据被当客户端参数错（E30509 是 400）聚合且无任何日志是 G-95-1 的
            // 另外两点：这里补 WARN（带 key/版本/主键），列表照常返回并标坏行。
            String reason = "模板 " + template.templateKey() + " 第 " + template.version()
                + " 版骨架损坏：" + e.renderMessage() + "；该模板已损坏，请重新存为模板";
            log.warn("模板列表跳过损坏骨架行：templateKey={} version={} id={} 原因={}",
                template.templateKey(), template.version(), template.id(), e.renderMessage());
            return new TemplateSummary(template.templateKey(), template.templateName(),
                template.version(), template.remark(), 0, 0, false, reason);
        }
        return new TemplateSummary(template.templateKey(), template.templateName(),
            template.version(), template.remark(), structure.tasks.size(),
            structure.dependencies == null ? 0 : structure.dependencies.size(),
            true, null);
    }

    /**
     * 版本列表（S-79）：同一 templateKey 的全部未删版本，新→旧，供向导选版。
     *
     * <p>骨架损坏同 {@link #listLatest}：只标坏该行（{@code readable=false} + WARN），
     * 其余版本照常列出。一个版本也查不到（key 写错或全部软删）仍报 {@code E30509}：
     * 空列表在这个接口里只会是「查错模板」，回空会让向导以为该模板没有历史版本。
     *
     * @throws BusinessException 模板无任何未删版本或某版骨架损坏，均 {@code E30509}
     */
    public List<TemplateSummary> listVersions(String templateKey) {
        List<PlanTemplate> versions = templateRepository.listByKey(templateKey);
        if (versions.isEmpty()) {
            throw new BusinessException(ErrorCode.E30509, "模板不存在或已删除：" + templateKey);
        }
        return versions.stream().map(this::summarize).toList();
    }

    /**
     * 软删指定版本（G-95-1，S-106）：坏版本落库即永久存留、前端也无入口，只能改库。
     *
     * <p>软删只置 {@code deleted_at}（模板行写下即不可变，绝不物理删除、也不改骨架），
     * 版本号含软删行参与 {@code nextVersion} 计算故永不复用；删掉最新版后
     * {@code findLatest} 自然地回落到上一版，不用额外改任何读路径。
     *
     * <p>身份门槛：模板库是全局共享的，本仓没有平台级管理员角色，沿用实例化入口
     * 同一口径——只要求已认证（{@code operatorId <= 0} → {@code E10002}），
     * 代码里与切片文档写明「细粒度授权待全局角色口径」。
     *
     * @return 软删影响行数（1 = 已删）
     * @throws BusinessException 未认证 {@code E10002}；版本不存在或已删除 {@code E30509}
     */
    @Transactional
    public int deleteVersion(String templateKey, int version, long operatorId) {
        if (operatorId <= 0) {
            throw new BusinessException(ErrorCode.E10002);
        }
        PlanTemplate template = templateRepository.findByKeyAndVersion(templateKey, version)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30509,
                "模板不存在或已删除：" + templateKey + " 第 " + version + " 版"));
        int affected = templateRepository.softDelete(template.id(), operatorId);
        if (affected == 0) {
            throw new BusinessException(ErrorCode.E30509,
                "模板不存在或已删除：" + templateKey + " 第 " + version + " 版");
        }
        log.info("模板版本已软删：templateKey={} version={} id={} operator={}",
            templateKey, version, template.id(), operatorId);
        return affected;
    }

    /**
     * 把指定计划的当前结构存为该模板的下一版（S-79，模板写入入口）。
     *
     * <p>语义就是 {@link #saveVersion}：<b>追加新版本</b>（版本号取库内 max+1，含软删行），
     * 并发撞版本唯一约束报 {@code E30509}，绝不静默覆盖已写下的版本。
     * 与 saveVersion 同一事务：导出后若插入失败，不会留下半成品。
     *
     * <p><b>计划级授权</b>（G-82-1）：请求体里的 {@code planId} 不在 URI 上，
     * {@code PlanAccessInterceptor} 按路径/查询参数解不出计划，这一条写入路径此前对
     * 匿名与非成员一律放行——等于任何人都能把他人计划的任务树/依赖/成员/自定义字段定义
     * 导出成模板再读回来。这里按拦截器同一口径自判：未认证 {@code E10002}；计划不存在
     * {@code E20002}；非 OWNER|EDITOR（含 VIEWER/AUDITOR 与陌生人）{@code E10003}。
     *
     * @throws BusinessException 未认证 {@code E10002}、无编辑权限 {@code E10003}、
     *     计划不存在 {@code E20002}、骨架为空/非法或并发撞版 {@code E30509}
     */
    @Transactional
    public SavedVersion saveFromPlan(long planId, String templateKey, String templateName,
                                     String remark, long operatorId) {
        requireEditor(planId, operatorId);
        String structure = exportStructure(planId);
        PlanTemplate saved = saveVersion(templateKey, templateName, structure, remark, operatorId);
        return new SavedVersion(saved.id(), saved.templateKey(), saved.templateName(),
            saved.version());
    }

    /** 存为模板要能读走计划结构，只允许 OWNER|EDITOR（G-82-1；口径同拦截器写操作）。 */
    private void requireEditor(long planId, long operatorId) {
        if (operatorId <= 0) {
            throw new BusinessException(ErrorCode.E10002);
        }
        PlanRole role = sources.members().findRole(planId, operatorId).orElse(null);
        if (role != null && role.canEditStructure()) {
            return;
        }
        // 计划不存在与「有这个计划但我没权限」分开报，与拦截器同口径
        if (sources.plans().findById(planId).isEmpty()) {
            throw new BusinessException(ErrorCode.E20002);
        }
        throw new BusinessException(ErrorCode.E10003, "编辑");
    }

    private PlanCalendar defaultCalendar(Plan plan) {
        Long calendarId = plan.calendarId();
        if (calendarId == null) {
            return null;
        }
        return sources.calendars().findById(calendarId).orElse(null);
    }

    /**
     * 把骨架存为该 {@code templateKey} 的下一版（无任何版本时为第 1 版）。
     *
     * @param structureJson 骨架 JSON 文本，必须为 JSON 对象（结构校验在 {@link PlanTemplate}）
     * @return 已落库并回填主键的模板
     * @throws BusinessException 结构非法或并发保存撞版本唯一约束，均 {@code E30509}
     */
    @Transactional
    public PlanTemplate saveVersion(String templateKey, String templateName, String structureJson,
                                    String remark, long operatorId) {
        int next = templateRepository.nextVersion(templateKey);
        PlanTemplate draft = PlanTemplate.versioned(templateKey, templateName, next,
            structureJson, remark);
        try {
            return templateRepository.insert(draft, operatorId);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ErrorCode.E30509,
                "模板 " + templateKey + " 第 " + next + " 版已被并发保存，请刷新后重试");
        }
    }
}
