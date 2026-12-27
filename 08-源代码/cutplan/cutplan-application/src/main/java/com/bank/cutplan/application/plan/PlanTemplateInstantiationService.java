package com.bank.cutplan.application.plan;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.PlanTemplate;
import com.bank.cutplan.plan.domain.TemplateStructure;
import com.bank.cutplan.plan.domain.TemplateStructureCodec;
import com.bank.cutplan.plan.domain.TemplateWindowProjector;
import com.bank.cutplan.plan.domain.WorkPeriod;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.plan.domain.repository.PlanTemplateRepository;
import com.bank.cutplan.schedule.domain.service.CalendarCalculator;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.transaction.annotation.Transactional;

/**
 * 计划模板实例化服务·第一段：计划 + 默认日历落库并推算任务时间窗（需求 4.22，S-20b3b2b1）。
 *
 * <p>套用模板建计划的落库顺序被库结构钉死：{@code plan.calendar_id} 是 NOT NULL 且无外键，
 * 而 {@code plan_calendar.plan_id} 有外键指向 {@code plan}——只能
 * 「插 plan（日历占位 0）→ 在新主键下插日历 → 回写 {@code calendar_id}」。
 * 占位值只在同一个事务里存在，回写失败会连计划一起回滚，不会留下 {@code calendar_id = 0} 的孤儿。
 *
 * <p>视图口径（刻意的取舍，写下来防以后被当缺陷改掉）：
 * <ul>
 *   <li><b>新计划号由调用方给</b>：服务不发明编号规则（那是业务口径）；
 *       撞号由 {@link PlanRepository#insert} 译成 {@code E20005} 抛出，含已软删的历史编号。</li>
 *   <li><b>骨架不含日历 → 建 7×24 默认日历</b>：{@code plan.calendar_id} 不允许为空，
 *       若沿用占位 0，新计划的任务排程会指向一本不存在的日历。宁可给一本「算多了只是排得紧」
 *       的全天候日历（同 {@link PlanCalendar#continuous}），也不留 0。</li>
 *   <li><b>不复制节假日</b>：骨架只带日历规则（见 {@link TemplateStructure.TemplateCalendar}），
 *       节假日属计划实例，新计划从空表开始。</li>
 *   <li><b>不复制</b>历史、基线、实际时间、约束/锁定：骨架里本来就没有这些字段。</li>
 * </ul>
 *
 * <p>任务树（编号重分配/WBS）、依赖边、成员、自定义字段定义的落库不在本段，
 * 故返回值只交接 {@code ref → 时间窗}（见 {@link InstantiatedPlan}）。
 */
public class PlanTemplateInstantiationService {

    /** 骨架不含日历时新建的默认日历名。 */
    static final String FALLBACK_CALENDAR_NAME = "默认日历（全天候）";

    private final PlanTemplateRepository templateRepository;
    private final TemplateStructureCodec codec;
    private final PlanRepository planRepository;
    private final PlanCalendarRepository calendarRepository;

    public PlanTemplateInstantiationService(PlanTemplateRepository templateRepository,
                                            TemplateStructureCodec codec,
                                            PlanRepository planRepository,
                                            PlanCalendarRepository calendarRepository) {
        this.templateRepository = Objects.requireNonNull(templateRepository, "templateRepository");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.planRepository = Objects.requireNonNull(planRepository, "planRepository");
        this.calendarRepository = Objects.requireNonNull(calendarRepository,
            "calendarRepository");
    }

    /**
     * 套用某模板的最新未删版本，在新窗口下建出一个空的（仅计划+日历）新计划。
     *
     * @param templateKey 模板标识
     * @param newPlanCode 新计划编号（全局唯一，含已软删历史；撞号抛 {@code E20005}）
     * @param newPlanName 新计划名称
     * @param batchNo     投产批次
     * @param window      新计划投产窗口（非空；任务时间按此窗口起点推算）
     * @param operatorId  操作人
     * @return 新计划主键、默认日历主键与 {@code ref → 时间窗}
     * @throws BusinessException 模板不存在或骨架非法 {@code E30509}；编号撞号 {@code E20005}；
     *                           窗口为空 {@code E20003}
     */
    @Transactional
    public InstantiatedPlan instantiate(String templateKey, String newPlanCode, String newPlanName,
                                        String batchNo, TimeRange window, long operatorId) {
        PlanTemplate template = templateRepository.findLatest(templateKey)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30509,
                "模板不存在或已删除：" + templateKey));
        // codec.read 内部已做 validate（见 JacksonTemplateStructureCodec），这里不重复校验
        TemplateStructure structure = codec.read(template.structure());

        // 占位 0：plan.calendar_id NOT NULL 且无外键，真实值在插完日历后回写
        Plan draft = Plan.create(newPlanCode, newPlanName, batchNo, window, 0L);
        long planPk = planRepository.insert(draft, operatorId);

        PlanCalendar calendar = buildCalendar(structure, planPk);
        long calendarId = calendarRepository.insert(calendar, operatorId);
        if (calendar.id() == null) {
            // 仓储契约要求 insert 回填身份（见 PlanCalendarRepository.insert）。
            // 漏回填时若不在此拦下，CalendarCalculator.of 会以 NPE 的形式在推算深处炸，
            // 报错点与真因（仓储没回填）相隔很远。
            throw new IllegalStateException("日历落库后未回填主键，无法推算时间窗");
        }
        if (planRepository.updateCalendarId(planPk, calendarId, operatorId) != 1) {
            // 可达性说明：计划是本事务刚插入的，同事务内不可能被删；
            // 走到这里说明 updateCalendarId 的 SQL 条件写错（例如多带了 status 过滤）。
            // 若将来实例化改成「复用已有草稿计划」，此处必须回来补用例。
            throw new IllegalStateException("回写计划默认日历未命中：" + planPk);
        }

        Map<String, TimeRange> windows = TemplateWindowProjector.project(structure,
            window.start(), CalendarCalculator.of(calendar), calendarId);
        return new InstantiatedPlan(planPk, calendarId, template.templateKey(),
            template.version(), windows);
    }

    /**
     * 按骨架建新计划的默认日历；骨架不含日历则退化为 7×24 全天候日历。
     *
     * <p>骨架只带「规则」，节假日一律从空表开始（不复制来源计划的节假日）。
     */
    private static PlanCalendar buildCalendar(TemplateStructure structure, long planPk) {
        TemplateStructure.TemplateCalendar c = structure.calendar;
        if (c == null) {
            return PlanCalendar.continuous(planPk, FALLBACK_CALENDAR_NAME);
        }
        List<WorkPeriod> periods = new ArrayList<>();
        for (String p : c.periods) {
            int dash = p.indexOf('-');
            periods.add(WorkPeriod.of(p.substring(0, dash), p.substring(dash + 1)));
        }
        return PlanCalendar.create(planPk, c.calName, c.dayMinutes,
            List.copyOf(c.workWeek), periods, List.of());
    }
}
