package com.bank.cutplan.plan.domain;

import com.bank.cutplan.meta.domain.model.CustomField;
import com.bank.cutplan.meta.domain.model.CustomFieldType;
import com.bank.cutplan.meta.domain.model.CustomFieldValidation;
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
 * 依赖关系、默认日历规则、成员/角色与手工自定义字段定义（S-20b2b）。
 * 刻意<b>不</b>带：计划时间与约束日期、截止/实际时间、历史/基线/审计、
 * 成员变更历史与任务级字段取值。
 * 把这些绝对时点带进模板，套用到新窗口时只会得到一份「时间全错但看不出错」的计划。
 *
 * <p>领域层不碰 JSON 框架：文本编解码走端口 {@code TemplateStructureCodec}（基础设施层 Jackson 实现），
 * 本类只负责结构不变式（ref 唯一、父引用存在且无环、依赖端点存在且不重复、
 * 成员不重复且角色合法、字段键不重复且类型合法）。
 */
public final class TemplateStructure {

    /** 当前骨架格式版本；读到更高版本直接拒绝，避免旧代码把新字段静默丢掉。 */
    public static final int SCHEMA_VERSION = 1;

    private static final int MIN_DAY_MINUTES = 60;
    private static final int MAX_DAY_MINUTES = 1440;
    private static final int MAX_DATA_SCOPE = 32;

    public int schemaVersion;
    public List<TemplateTask> tasks;
    public List<TemplateDependency> dependencies;
    public TemplateCalendar calendar;
    /** 成员/角色（不含变更历史）；旧骨架无此块时为 null，校验时归一为空表。 */
    public List<TemplateMember> members;
    /** 手工自定义字段定义（仅 TEXT/NUMBER/DATE/ENUM，公式列不在此列）。 */
    public List<TemplateField> fields;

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
        /**
         * 是否活动（G-93-1，需求 4.23）。
         *
         * <p><b>必须是包装类</b>：老骨架 JSON 里没有这个键，反序列化得到 {@code null}，
         * 一律按 {@code true} 解释（{@link #isActive()}）——照抄 {@code boolean milestone}
         * 会让键缺失读成 {@code false}，把历史模板套出的任务<b>全部静默停用</b>。
         * 也不升 {@code SCHEMA_VERSION}：升版会把存量模板整批拒掉（等值校验）。
         */
        public Boolean active;

        /** 生效的活动标记：缺键（null）视为活动。 */
        public boolean isActive() {
            return active == null || active;
        }
    }

    /** 依赖边。只支持 FS（Q17 未复开其它类型），lag 可为负（提前量）。 */
    public static final class TemplateDependency {
        public String fromRef;
        public String toRef;
        public String depType;
        public int lagMinutes;
    }

    /** 成员条目：只带「谁以什么角色参与」，不带 created_at/created_by 等变更线索。 */
    public static final class TemplateMember {
        public long userId;
        public String role;
        public String dataScope;
    }

    /** 自定义字段定义条目；{@code validation} 与 {@link CustomFieldValidation} 同构。 */
    public static final class TemplateField {
        public String fieldKey;
        public String fieldName;
        public String fieldType;
        public CustomFieldValidation validation;
        public int sortNo;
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
        return of(tasks, dependencies, calendar, List.of(), List.of());
    }

    /**
     * 从计划现状抽取完整骨架（含成员与自定义字段定义，S-20b2b）。
     *
     * @param members 计划成员（只取 userId/role/dataScope）
     * @param fields  计划级手工自定义字段定义（公式列不进来）
     */
    public static TemplateStructure of(List<Task> tasks, List<Dependency> dependencies,
                                       PlanCalendar calendar, List<PlanMember> members,
                                       List<CustomField> fields) {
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
        s.members = new ArrayList<>();
        if (members != null) {
            for (PlanMember m : members) {
                s.members.add(toTemplateMember(m));
            }
        }
        s.fields = new ArrayList<>();
        if (fields != null) {
            for (CustomField f : fields) {
                s.fields.add(toTemplateField(f));
            }
        }
        s.validate();
        return s;
    }

    private static TemplateMember toTemplateMember(PlanMember m) {
        TemplateMember tm = new TemplateMember();
        tm.userId = m.userId();
        tm.role = m.role().name();
        tm.dataScope = m.dataScope();
        return tm;
    }

    private static TemplateField toTemplateField(CustomField f) {
        TemplateField tf = new TemplateField();
        tf.fieldKey = f.fieldKey();
        tf.fieldName = f.fieldName();
        tf.fieldType = f.fieldType().name();
        tf.validation = f.validation();
        tf.sortNo = f.sortNo();
        return tf;
    }

    private static TemplateTask toTemplateTask(Task t, Map<Long, String> refByPk) {
        TemplateTask tt = new TemplateTask();
        tt.ref = refByPk.get(t.id());
        tt.parentRef = t.parentId() == null ? null : refByPk.get(t.parentId());
        tt.name = t.name();
        tt.durationMinutes = t.isMilestone() ? 0 : t.duration().minutes();
        tt.milestone = t.isMilestone();
        tt.sortNo = t.sortNo();
        tt.active = t.active();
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
        // schemaVersion 是 int：老骨架若缺这个键，反序列化得 0（不是 1）→ 原等值校验把
        // 旧骨架一律拒掉（G-94-1，S-106）。缺键按 v1 解释并回写字段值，使后续写出的
        // 骨架、以及任何读 schemaVersion 的调用方看到的都是 1。
        if (schemaVersion == 0) {
            schemaVersion = SCHEMA_VERSION;
        }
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
        checkInactiveSummary(tasks);
        if (calendar != null) {
            checkCalendar(calendar);
        }
        checkMembers();
        checkFields();
    }

    /**
     * 汇总任务不可停用（与 {@code Task.deactivate()} 的 {@code ensureNotSummary} 同口径）：
     * 汇总行是子任务时间的聚合投影，停用后聚合口径无法解释。
     *
     * <p>正常导出产不出「停用的父节点」（领域层不允许停用汇总），这里只拦手改 JSON / 绕过导出的骨架；
     * 不在读取时拦下的话，实例化会写到一半才由 {@code deactivate()} 抛 {@code E30204}。
     */
    private static void checkInactiveSummary(List<TemplateTask> tasks) {
        Set<String> parents = new HashSet<>();
        for (TemplateTask t : tasks) {
            if (t.parentRef != null) {
                parents.add(t.parentRef);
            }
        }
        for (TemplateTask t : tasks) {
            if (!t.isActive() && parents.contains(t.ref)) {
                throw new BusinessException(ErrorCode.E30509,
                    "汇总任务不可停用：" + t.ref);
            }
        }
    }

    private void checkMembers() {
        if (members == null) {
            members = new ArrayList<>();
        }
        Set<Long> users = new HashSet<>();
        for (TemplateMember m : members) {
            if (m == null) {
                throw new BusinessException(ErrorCode.E30509, "模板骨架成员项不能为空");
            }
            if (m.userId <= 0) {
                throw new BusinessException(ErrorCode.E30509, "模板骨架成员用户 id 非法：" + m.userId);
            }
            if (!users.add(m.userId)) {
                throw new BusinessException(ErrorCode.E30509, "模板骨架成员重复：" + m.userId);
            }
            if (!isRole(m.role)) {
                throw new BusinessException(ErrorCode.E30509, "模板骨架成员角色非法：" + m.role);
            }
            if (m.dataScope != null && m.dataScope.length() > MAX_DATA_SCOPE) {
                throw new BusinessException(ErrorCode.E30509,
                    "模板骨架成员数据范围超过 32 字：" + m.userId);
            }
        }
    }

    private static boolean isRole(String role) {
        if (role == null) {
            return false;
        }
        try {
            PlanRole.valueOf(role);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private void checkFields() {
        if (fields == null) {
            fields = new ArrayList<>();
        }
        Set<String> keys = new HashSet<>();
        for (TemplateField f : fields) {
            if (f == null) {
                throw new BusinessException(ErrorCode.E30509, "模板骨架字段项不能为空");
            }
            if (f.fieldKey == null || f.fieldKey.isBlank()
                || f.fieldKey.length() > CustomField.MAX_KEY_LENGTH) {
                throw new BusinessException(ErrorCode.E30509,
                    "模板骨架字段键不能为空且不超过 50 字符：" + f.fieldKey);
            }
            if (!keys.add(f.fieldKey)) {
                throw new BusinessException(ErrorCode.E30509, "模板骨架字段键重复：" + f.fieldKey);
            }
            if (f.fieldName == null || f.fieldName.isBlank()
                || f.fieldName.length() > CustomField.MAX_NAME_LENGTH) {
                throw new BusinessException(ErrorCode.E30509,
                    "模板骨架字段名称不能为空且不超过 100 字符：" + f.fieldKey);
            }
            if (!isFieldType(f.fieldType)) {
                throw new BusinessException(ErrorCode.E30509,
                    "模板骨架字段类型非法：" + f.fieldKey + " " + f.fieldType);
            }
            if (f.sortNo < 0) {
                throw new BusinessException(ErrorCode.E30509, "模板骨架字段顺序不能为负：" + f.fieldKey);
            }
            if (f.validation == null) {
                f.validation = CustomFieldValidation.NONE;
            }
        }
    }

    private static boolean isFieldType(String type) {
        if (type == null) {
            return false;
        }
        for (CustomFieldType t : CustomFieldType.values()) {
            if (t.name().equals(type)) {
                return true;
            }
        }
        return false;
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
            // G-109-1（陈黎 2027-01-02 定方案 A）：父任务依赖自己的子/孙任务。
            // 汇总窗口是子孙窗口的包络（TemplateWindowProjector），这种边在推算口径下构成
            // 隐式环 → 原先要等推算阶段才报「存在环，无法推算时间」，用户并未建环却被说成环。
            // 此处提前拦并点名父子任务名；真环仍由推算阶段兜底（本方法不查依赖环）。
            if (isAncestor(d.fromRef, d.toRef, byRef)) {
                TemplateTask parent = byRef.get(d.fromRef);
                TemplateTask child = byRef.get(d.toRef);
                throw new BusinessException(ErrorCode.E30509,
                    "任务" + parent.name + "(" + parent.ref + ")不能依赖自己的子任务"
                        + child.name + "(" + child.ref + ")");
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

    /** {@code ancestorRef} 是否为 {@code ref} 的上级（父/祖父/…），按 parentRef 链上溯。 */
    private static boolean isAncestor(String ancestorRef, String ref,
                                      Map<String, TemplateTask> byRef) {
        Set<String> seen = new HashSet<>();
        TemplateTask cur = byRef.get(ref);
        String cursor = cur == null ? null : cur.parentRef;
        while (cursor != null && seen.add(cursor)) {
            if (cursor.equals(ancestorRef)) {
                return true;
            }
            TemplateTask parent = byRef.get(cursor);
            cursor = parent == null ? null : parent.parentRef;
        }
        return false;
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
