package com.bank.cutplan.plan.domain;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 计划模板骨架（需求 4.22，S-20b）。
 *
 * <p>只承载「换一个项目窗口还能复用」的部分：任务树（层级/名称/工期/里程碑）、
 * 依赖关系与默认日历规则。刻意<b>不</b>带：计划时间与约束日期、截止/实际时间、
 * 历史/基线/审计、成员与自定义字段定义（它们随计划实例走，见 S-20b2 的应用层拼接）。
 * 把这些绝对时点带进模板，套用到新窗口时只会得到一份「时间全错但看不出错」的计划。
 *
 * <p>领域层不碰 JSON 框架：文本编解码走端口 {@code TemplateStructureCodec}（基础设施层 Jackson 实现），
 * 本类只负责结构不变式（ref 唯一、父引用存在且无环、依赖端点存在且不重复）。
 */
public final class TemplateStructure {

    /** 当前骨架格式版本；读到更高版本直接拒绝，避免旧代码把新字段静默丢掉。 */
    public static final int SCHEMA_VERSION = 1;

    private static final int MIN_DAY_MINUTES = 60;
    private static final int MAX_DAY_MINUTES = 1440;

    public int schemaVersion;
    public List<TemplateTask> tasks;
    public List<TemplateDependency> dependencies;
    public TemplateCalendar calendar;

    public TemplateStructure() {
    }

    /** 任务树节点。{@code ref} 是模板内占位标识，实例化时重新编号，不复用 task_pk。 */
    public static final class TemplateTask {
        public String ref;
        public String parentRef;
        public String name;
        public int durationMinutes;
        public boolean milestone;
        public int sortNo;
    }

    /** 依赖边。只支持 FS（Q17 未复开其它类型），lag 可为负（提前量）。 */
    public static final class TemplateDependency {
        public String fromRef;
        public String toRef;
        public String depType;
        public int lagMinutes;
    }

    /** 默认日历：只带「规则」（日时长/工作周/工作时段），不带具体节假日（属计划实例）。 */
    public static final class TemplateCalendar {
        public String calName;
        public int dayMinutes;
        public List<Integer> workWeek;
        /** 形如 {@code 20:00-23:59}，与 {@link WorkPeriod} 的起止时刻口径一致。 */
        public List<String> periods;
    }

    /**
     * 从计划现状抽取骨架。
     *
     * @param tasks        未删除任务（含摘要与里程碑）
     * @param dependencies 计划内依赖
     * @param calendar     默认日历，可为 null
     */
    public static TemplateStructure of(List<Task> tasks, List<Dependency> dependencies,
                                       PlanCalendar calendar) {
        TemplateStructure s = new TemplateStructure();
        s.schemaVersion = SCHEMA_VERSION;
        s.tasks = new ArrayList<>();
        s.dependencies = new ArrayList<>();
        Map<Long, String> refByPk = new HashMap<>();
        for (Task t : tasks) {
            refByPk.put(t.id(), "T" + t.taskId().value());
        }
        for (Task t : tasks) {
            s.tasks.add(toTemplateTask(t, refByPk));
        }
        for (Dependency d : dependencies) {
            String from = refByPk.get(d.predecessorId());
            String to = refByPk.get(d.successorId());
            if (from == null || to == null) {
                continue;
            }
            TemplateDependency td = new TemplateDependency();
            td.fromRef = from;
            td.toRef = to;
            td.depType = d.depType();
            td.lagMinutes = d.lagMinutes();
            s.dependencies.add(td);
        }
        s.calendar = toTemplateCalendar(calendar);
        s.validate();
        return s;
    }

    private static TemplateTask toTemplateTask(Task t, Map<Long, String> refByPk) {
        TemplateTask tt = new TemplateTask();
        tt.ref = refByPk.get(t.id());
        tt.parentRef = t.parentId() == null ? null : refByPk.get(t.parentId());
        tt.name = t.name();
        tt.durationMinutes = t.isMilestone() ? 0 : t.duration().minutes();
        tt.milestone = t.isMilestone();
        tt.sortNo = t.sortNo();
        return tt;
    }

    private static TemplateCalendar toTemplateCalendar(PlanCalendar calendar) {
        if (calendar == null) {
            return null;
        }
        TemplateCalendar c = new TemplateCalendar();
        c.calName = calendar.calName();
        c.dayMinutes = calendar.dayMinutes();
        c.workWeek = new ArrayList<>(calendar.workWeek());
        c.periods = new ArrayList<>();
        for (WorkPeriod p : calendar.workPeriods()) {
            c.periods.add(p.start() + "-" + p.end());
        }
        return c;
    }

    /** 全量校验（导出与解析两侧共用）。规则见类注释。 */
    public void validate() {
        if (schemaVersion != SCHEMA_VERSION) {
            throw new BusinessException(ErrorCode.E30509,
                "模板骨架版本不支持：" + schemaVersion);
        }
        if (tasks == null || tasks.isEmpty()) {
            throw new BusinessException(ErrorCode.E30509, "模板骨架至少包含一个任务");
        }
        Map<String, TemplateTask> byRef = new HashMap<>();
        for (TemplateTask t : tasks) {
            checkTask(t, byRef);
        }
        for (TemplateTask t : tasks) {
            checkParentAndCycle(t, byRef);
        }
        checkDependencies(byRef);
        if (calendar != null) {
            checkCalendar(calendar);
        }
    }

    private static void checkTask(TemplateTask t, Map<String, TemplateTask> byRef) {
        if (t == null) {
            throw new BusinessException(ErrorCode.E30509, "模板骨架任务项不能为空");
        }
        if (t.ref == null || t.ref.isBlank()) {
            throw new BusinessException(ErrorCode.E30509, "模板骨架任务缺少引用标识");
        }
        if (byRef.put(t.ref, t) != null) {
            throw new BusinessException(ErrorCode.E30509, "模板骨架任务引用重复：" + t.ref);
        }
        if (t.name == null || t.name.isBlank()) {
            throw new BusinessException(ErrorCode.E30509, "模板骨架任务名称不能为空：" + t.ref);
        }
        if (t.durationMinutes < 0) {
            throw new BusinessException(ErrorCode.E30509, "模板骨架任务工期不能为负：" + t.ref);
        }
        if (t.milestone && t.durationMinutes != 0) {
            throw new BusinessException(ErrorCode.E30509, "里程碑工期必须为零：" + t.ref);
        }
    }

    private static void checkParentAndCycle(TemplateTask t, Map<String, TemplateTask> byRef) {
        if (t.parentRef == null) {
            return;
        }
        if (t.parentRef.equals(t.ref)) {
            throw new BusinessException(ErrorCode.E30509, "任务不能以自身为父：" + t.ref);
        }
        if (!byRef.containsKey(t.parentRef)) {
            throw new BusinessException(ErrorCode.E30509,
                "父任务引用不存在：" + t.ref + " -> " + t.parentRef);
        }
        Set<String> seen = new HashSet<>();
        String cursor = t.ref;
        while (cursor != null) {
            if (!seen.add(cursor)) {
                throw new BusinessException(ErrorCode.E30509, "任务层级存在环：" + t.ref);
            }
            TemplateTask cur = byRef.get(cursor);
            cursor = cur == null ? null : cur.parentRef;
        }
    }

    private void checkDependencies(Map<String, TemplateTask> byRef) {
        if (dependencies == null) {
            dependencies = new ArrayList<>();
        }
        Set<String> pairs = new HashSet<>();
        for (TemplateDependency d : dependencies) {
            if (d == null || d.fromRef == null || d.toRef == null) {
                throw new BusinessException(ErrorCode.E30509, "依赖缺少端点");
            }
            if (!byRef.containsKey(d.fromRef) || !byRef.containsKey(d.toRef)) {
                throw new BusinessException(ErrorCode.E30509,
                    "依赖端点不存在：" + d.fromRef + " -> " + d.toRef);
            }
            if (d.fromRef.equals(d.toRef)) {
                throw new BusinessException(ErrorCode.E30509, "任务不能依赖自身：" + d.fromRef);
            }
            if (!"FS".equals(d.depType)) {
                throw new BusinessException(ErrorCode.E30509, "仅支持 FS 依赖：" + d.depType);
            }
            if (!pairs.add(d.fromRef + "->" + d.toRef)) {
                throw new BusinessException(ErrorCode.E30509,
                    "同一对任务重复依赖：" + d.fromRef + " -> " + d.toRef);
            }
        }
    }

    private static void checkCalendar(TemplateCalendar c) {
        if (c.dayMinutes < MIN_DAY_MINUTES || c.dayMinutes > MAX_DAY_MINUTES) {
            throw new BusinessException(ErrorCode.E30509,
                "日历日工作时长须在 60~1440 分钟：" + c.dayMinutes);
        }
        if (c.workWeek == null || c.workWeek.isEmpty()) {
            throw new BusinessException(ErrorCode.E30509, "日历工作周不能为空");
        }
        Set<Integer> days = new HashSet<>();
        for (Integer day : c.workWeek) {
            if (day == null || day < 1 || day > 7 || !days.add(day)) {
                throw new BusinessException(ErrorCode.E30509, "日历工作周取值非法：" + day);
            }
        }
        if (c.periods == null || c.periods.isEmpty()) {
            throw new BusinessException(ErrorCode.E30509, "日历工作时段不能为空");
        }
        for (String p : c.periods) {
            parsePeriod(p);
        }
    }

    private static WorkPeriod parsePeriod(String p) {
        if (p == null) {
            throw new BusinessException(ErrorCode.E30509, "日历工作时段不能为空");
        }
        int dash = p.indexOf('-');
        if (dash <= 0 || dash == p.length() - 1) {
            throw new BusinessException(ErrorCode.E30509, "日历工作时段格式非法：" + p);
        }
        try {
            return WorkPeriod.of(p.substring(0, dash), p.substring(dash + 1));
        } catch (RuntimeException e) {
            throw new BusinessException(ErrorCode.E30509, "日历工作时段格式非法：" + p);
        }
    }
}
