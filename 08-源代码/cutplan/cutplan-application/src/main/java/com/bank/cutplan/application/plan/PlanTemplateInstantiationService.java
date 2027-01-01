package com.bank.cutplan.application.plan;

import com.bank.cutplan.meta.domain.model.CustomField;
import com.bank.cutplan.meta.domain.model.CustomFieldType;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.PlanMember;
import com.bank.cutplan.plan.domain.PlanRole;
import com.bank.cutplan.plan.domain.PlanTemplate;
import com.bank.cutplan.plan.domain.TemplateStructure;
import com.bank.cutplan.plan.domain.TemplateStructureCodec;
import com.bank.cutplan.plan.domain.TemplateTaskPlan;
import com.bank.cutplan.plan.domain.TemplateWindowProjector;
import com.bank.cutplan.plan.domain.WorkPeriod;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.plan.domain.repository.PlanTemplateRepository;
import com.bank.cutplan.schedule.domain.service.CalendarCalculator;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import com.bank.cutplan.task.domain.service.TaskIdGenerator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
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
    private final TaskRepository taskRepository;
    private final TaskIdGenerator idGenerator;
    private final InstantiationPorts ports;

    public PlanTemplateInstantiationService(PlanTemplateRepository templateRepository,
                                            TemplateStructureCodec codec,
                                            PlanRepository planRepository,
                                            PlanCalendarRepository calendarRepository,
                                            TaskRepository taskRepository,
                                            TaskIdGenerator idGenerator,
                                            InstantiationPorts ports) {
        this.templateRepository = Objects.requireNonNull(templateRepository, "templateRepository");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.planRepository = Objects.requireNonNull(planRepository, "planRepository");
        this.calendarRepository = Objects.requireNonNull(calendarRepository,
            "calendarRepository");
        this.taskRepository = Objects.requireNonNull(taskRepository, "taskRepository");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
        this.ports = Objects.requireNonNull(ports, "ports");
    }

    /**
     * 套用某模板的最新未删版本，在新窗口下建出一个空的（仅计划+日历）新计划。
     *
     * @param templateKey 模板标识
     * @param newPlanCode 新计划编号（全局唯一，含已软删历史；撞号抛 {@code E20005}）
     * @param newPlanName 新计划名称
     * @param batchNo     投产批次
     * @param window      新计划投产窗口（非空；任务时间按此窗口起点推算）
     * @param operatorId  操作人（必须为正：这是系统唯一的建计划入口，未认证请求不能建计划）
     * @return 新计划主键、默认日历主键与 {@code ref → 时间窗}
     * @throws BusinessException 未认证 {@code E10002}；模板不存在或骨架非法 {@code E30509}；
     *                           编号撞号 {@code E20005}；窗口为空 {@code E20003}
     */
    @Transactional
    public InstantiatedPlan instantiate(String templateKey, String newPlanCode, String newPlanName,
                                        String batchNo, TimeRange window, long operatorId) {
        // G-84-1：本端点是全系统唯一建计划入口（全仓无 POST /plans），且不在
        // PlanAccessInterceptor 的计划级授权五路内（路径变量叫 templateKey）→ 必须自判身份。
        // 门槛与 S-83 存为模板同口径（仅要求已认证），先于查模板：匿名者连「模板是否存在」都不该探到。
        if (operatorId <= 0) {
            throw new BusinessException(ErrorCode.E10002);
        }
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
            template.version(), windows, structure);
    }

    /**
     * 实例化第二段：把模板任务树落成新计划的任务行（需求 4.22，S-20b3b2b2）。
     *
     * <p>落库口径（写下来防以后被当缺陷改掉）：
     * <ul>
     *   <li><b>逐条重新取号</b>：模板的 {@code ref} 是来源计划的主键，绝不能当新任务的
     *       {@code task_id}；每条任务走 {@link TaskIdGenerator#next}（DB 序列，回滚不回退）。</li>
     *   <li><b>顺序即会话</b>：按 {@link TemplateTaskPlan} 的父先于子前序逐个插入，
     *       父插入后立刻拿到新主键供子引用；插入顺序由规划决定，不依赖模板原序。</li>
     *   <li><b>时间只来自新窗口</b>：{@code planTime} 取 {@link InstantiatedPlan#windows()}
     *       里推算好的新建窗口，不读来源计划的任何绝对时点；成因记 {@code IMPORT}
     *       （模板套用属导入语义，不是人工拖拽，也不能乱记为 MANUAL 污染撤销栈）。</li>
     *   <li><b>工期只给叶子</b>：汇总任务的工期由子任务聚合（I-6，{@code changeDuration} 会拒），
     *       故汇总不写工期、只在有子时打完 summary；里程碑工期恒 0（I-7）。</li>
     *   <li><b>绑定新计划的默认日历</b>：{@code calendar_id} 取实例化第一段建好的日历，
     *       不留 null（否则后续排程找不到日历）。</li>
     *   <li><b>停用状态得带过来</b>（G-93-1）：{@code Task.create} 一律活动，若骨架里带
     *       {@code active=false} 而此处不调 {@code deactivate()}，停用任务套模板后会静默复活
     *       （照样占工期、进关键路径与进度加权分母）。骨架里停用的汇总节点已在
     *       {@code TemplateStructure.validate} 拦下（汇总不可停用），此处不会撞 {@code E30204}。</li>
     * </ul>
     *
     * <p>不落：依赖边、成员、自定义字段定义、约束/锁定/实际时间（骨架里没有，分属后续切片）。
     *
     * @param created    实例化第一段产物（新计划主键、日历主键、骨架快照、时间窗）
     * @param operatorId 操作人（取号记账用）
     * @return {@code 模板 ref → 新任务主键}（供后续切片落依赖边使用）
     * @throws BusinessException 取号耗尽 {@code E30102}；层级超深 {@code E30202}
     */
    @Transactional
    public Map<String, Long> materializeTasks(InstantiatedPlan created, long operatorId) {
        Objects.requireNonNull(created, "created");
        List<TemplateTaskPlan.Node> nodes = TemplateTaskPlan.of(created.structure());
        Map<String, Long> pkByRef = new LinkedHashMap<>();
        for (TemplateTaskPlan.Node node : nodes) {
            Long parentPk = parentPkOf(pkByRef, node);
            TaskId taskId = idGenerator.next(created.planPk(), operatorId);
            Task task = Task.create(created.planPk(), taskId, node.name(), parentPk,
                WbsCode.of(node.wbsCode()), node.sortNo());
            if (node.milestone()) {
                task.markMilestone(true);
            } else if (!node.summary() && node.durationMinutes() > 0) {
                task.changeDuration(Duration.ofMinutes(node.durationMinutes()),
                    DurationUnit.MINUTE);
            }
            if (node.summary()) {
                task.markSummary(true);
            }
            if (!node.active()) {
                task.deactivate();
            }
            task.changeCalendar(created.calendarId());
            task.applySchedule(windowOf(created, node.ref()), ChangeCause.IMPORT);
            Long pk = taskRepository.save(task);
            pkByRef.put(node.ref(), pk);
        }
        return Collections.unmodifiableMap(pkByRef);
    }

    /**
     * 实例化第三段：把骨架的附属结构落成新计划的行（需求 4.22，S-20b3b2b3b）。
     *
     * <p>落库口径（写下来防以后被当缺陷改掉）：
     * <ul>
     *   <li><b>依赖两端必须翻译</b>：骨架的 {@code fromRef/toRef} 是模板内占位标识，
     *       新计划的 {@code predecessor_id/successor_id} 取 {@code materializeTasks} 回传的
     *       {@code ref → 新主键}，绝不查来源计划、也不复用原 task_pk。</li>
     *   <li><b>计划主键只取第一段产物</b>：依赖/成员/字段定义一律挂在新计划下，
     *       不从 {@code pkByRef} 里任取一个任务反推（那会在空模板时炸）。</li>
     *   <li><b>角色/类型按枚举落</b>：骨架存的是名字串，落库转 {@link PlanRole} /
     *       {@link CustomFieldType}，不用 {@code String} 绕过枚举约束。</li>
     *   <li><b>同事务一起成败</b>：三段由调用方放在同一事务里；本方法任一条失败
     *       （如依赖撞唯一约束 {@code E30303}）整段回滚，不留「有任务没边」的半成品计划。</li>
     * </ul>
     *
     * <p>不落：字段取值（模板骨架本就不带）、成员变更历史、基线/历史/实际时间。
     *
     * @param created    实例化第一段产物（新计划主键、骨架快照）
     * @param pkByRef    {@code 模板 ref → 新任务主键}（{@code materializeTasks} 的返回值）
     * @param operatorId 操作人（写 {@code created_by}）
     * @throws BusinessException 依赖自环 {@code E30301}、类型非 FS {@code E10001}、
     *                           重复依赖 {@code E30303}（骨架已校验，正常路径不会触发）
     */
    @Transactional
    public void materializeStructure(InstantiatedPlan created, Map<String, Long> pkByRef,
                                     long operatorId) {
        Objects.requireNonNull(created, "created");
        Objects.requireNonNull(pkByRef, "pkByRef");
        TemplateStructure structure = created.structure();
        long planPk = created.planPk();
        for (TemplateStructure.TemplateDependency d : structure.dependencies) {
            ports.dependencies().save(Dependency.create(planPk, pkOf(pkByRef, d.fromRef),
                pkOf(pkByRef, d.toRef), d.depType, d.lagMinutes));
        }
        // G-84-2（陈黎 2026-12-31 17:21 定）：实例化后调用者强制入新计划为 OWNER；
        // 模板成员中原 OWNER 降为 EDITOR（同一计划只有一个负责人，且必须是本次创建人），
        // 其余角色原样拷贝；模板无成员时新计划只有调用者一人，不再出现零成员计划。
        Map<Long, TemplateStructure.TemplateMember> byUser = new LinkedHashMap<>();
        for (TemplateStructure.TemplateMember m : structure.members) {
            byUser.put(m.userId, m);
        }
        TemplateStructure.TemplateMember callerRow = byUser.remove(operatorId);
        String callerScope = callerRow == null ? null : callerRow.dataScope;
        ports.members().insert(PlanMember.add(planPk, operatorId, PlanRole.OWNER,
            callerScope), operatorId);
        for (TemplateStructure.TemplateMember m : byUser.values()) {
            PlanRole role = PlanRole.valueOf(m.role);
            if (role == PlanRole.OWNER) {
                role = PlanRole.EDITOR;
            }
            ports.members().insert(PlanMember.add(planPk, m.userId, role, m.dataScope),
                operatorId);
        }
        for (TemplateStructure.TemplateField f : structure.fields) {
            CustomField field = new CustomField(null, planPk, f.fieldKey, f.fieldName,
                CustomFieldType.valueOf(f.fieldType), f.validation, f.sortNo);
            ports.fields().insert(field, operatorId);
        }
    }

    private static Long pkOf(Map<String, Long> pkByRef, String ref) {
        Long pk = pkByRef.get(ref);
        if (pk == null) {
            // 可达性说明：TemplateStructure.validate 已保证依赖端点 ref 必在 tasks 里，
            // 而 materializeTasks 对每个 tasks 节点都回填主键，故正常路径取不到。
            // 走到这里只可能是调用方漏了 materializeTasks、或把别的计划的主键表传了进来——
            // 那会把依赖挂到别的计划的任务上，宁可当场炸也不能静默写出错边。
            throw new IllegalStateException("依赖端点尚未落库，无法翻译为主键：" + ref);
        }
        return pk;
    }

    private static Long parentPkOf(Map<String, Long> pkByRef, TemplateTaskPlan.Node node) {
        if (node.parentRef() == null) {
            return null;
        }
        Long parentPk = pkByRef.get(node.parentRef());
        if (parentPk == null) {
            // 可达性说明：规划保证父先于子，父节点必定已插入并回填主键。
            // 走到这里说明规划顺序被改坏（例如改成按模板原序）——那会让子任务静默变顶级，
            // 所以宁可当场炸也不能留下无主的父子关系。
            throw new IllegalStateException("父任务尚未落库，无法确定 parent_id：" + node.ref());
        }
        return parentPk;
    }

    private static TimeRange windowOf(InstantiatedPlan created, String ref) {
        TimeRange window = created.windows().get(ref);
        if (window == null) {
            // 可达性说明：windows 由 TemplateWindowProjector 对同一份 structure.tasks
            // 逐条推算得出，键集合与 ref 集合恒等；缺键只可能是推算被截断或键被改写。
            throw new IllegalStateException("模板任务缺少推算好的时间窗：" + ref);
        }
        return window;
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
