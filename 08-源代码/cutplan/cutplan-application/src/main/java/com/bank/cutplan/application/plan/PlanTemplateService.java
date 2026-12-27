package com.bank.cutplan.application.plan;

import com.bank.cutplan.meta.domain.model.CustomField;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.PlanMember;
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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

/**
 * 计划模板服务（需求 4.22，S-20b2）。
 *
 * <p>只做两件事：从计划现状<b>导出骨架</b>、把骨架<b>存成新版本</b>。
 * <ul>
 *   <li><b>导出</b>：只取「换窗口还能复用」的部分（任务树/依赖/默认日历规则，见
 *       {@link TemplateStructure}），成员与自定义字段定义一并带出（S-20b2b/S-20b2c）；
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

    /** 模板列表行（S-20c1）：标识/名称/版本/备注 + 骨架解析出的任务数与依赖数。 */
    public record TemplateSummary(String templateKey, String templateName, int version,
                                  String remark, int taskCount, int dependencyCount) {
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
        List<PlanMember> members = sources.members().listByPlan(planId);
        List<CustomField> fields = sources.fields().listByPlan(planId);
        PlanCalendar calendar = defaultCalendar(plan);
        return codec.write(TemplateStructure.of(tasks, dependencies, calendar, members, fields));
    }

    /**
     * 模板列表：每个 templateKey 取最新未删版本，按 key 升序（S-20c1，模板列表页用）。
     *
     * <p>任务数/依赖数从骨架 JSON 解析后现算，不落库（模板行不可变，冗余计数列只会
     * 在将来换格式时变成第二份真相）。每行都走 {@link TemplateStructureCodec#read} 并
     * 校验——已存骨架损坏时必须报 {@code E30509} 并点名模板与版本号，不能让列表显示
     * 「0 个任务」或整页 500：这两种表现都会让人以为模板是空的而重新建一份。
     *
     * @throws BusinessException 某行骨架无法解析或校验失败，{@code E30509}
     */
    public List<TemplateSummary> listLatest() {
        return templateRepository.listLatest().stream().map(this::summarize).toList();
    }

    private TemplateSummary summarize(PlanTemplate template) {
        TemplateStructure structure;
        try {
            structure = codec.read(template.structure());
        } catch (BusinessException e) {
            throw new BusinessException(ErrorCode.E30509,
                "模板 " + template.templateKey() + " 第 " + template.version()
                    + " 版骨架损坏：" + e.renderMessage());
        }
        return new TemplateSummary(template.templateKey(), template.templateName(),
            template.version(), template.remark(), structure.tasks.size(),
            structure.dependencies == null ? 0 : structure.dependencies.size());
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
