package com.bank.cutplan.task.domain.model;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ClockSupport;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.event.DomainEvent;
import com.bank.cutplan.task.domain.event.TaskDurationChangedEvent;
import com.bank.cutplan.task.domain.event.TaskMovedEvent;
import com.bank.cutplan.task.domain.event.TaskTimeChangedEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 任务聚合根。
 *
 * <p>设计取向：**无 setter**。所有状态变更都必须走语义化方法，方法内校验不变式。
 * 理由很实际——Task 有 20 多个字段、12 条不变式，setter 一开，
 * 「工期改了但时间没重算」「汇总任务被直接赋工期」这类问题会从几十个入口漏进来。
 * 方法名同时充当业务词汇表：{@code moveTo}、{@code changeTime}、{@code lockTime}。
 *
 * <p>聚合只对自己的一致性负责：层级深度、跨计划挂载这类需要查库的校验放在
 * {@code HierarchyValidator}，本节只做「仅凭自身字段即可判定」的校验。
 */
public class Task {

    /** 任务名称长度上限。超过 200 字在甘特图上已无法阅读，属于录入错误。 */
    public static final int NAME_MAX_LEN = 200;

    private Long id;
    private TaskId taskId;
    private Long planId;
    private Long parentId;
    private WbsCode wbsCode;
    private int sortNo;
    private boolean summary;
    private String name;
    private Long stageId;
    private Long systemId;
    private TimeRange planTime;
    private Duration duration;
    private DurationUnit durationUnit;
    private Long calendarId;
    private boolean milestone;
    private boolean timeLocked;
    private ConstraintType constraintType;
    private Instant constraintDate;
    /** 截止日期（需求 4.24）：只做校验与预警，**不参与排程**，与约束（FNLT 等）解耦。 */
    private Instant deadline;
    private Instant actualStart;
    private Instant actualFinish;
    private TimeSource timeSource;
    private Long timeSourceBy;
    private Instant timeSourceAt;
    /** 是否活动（需求 4.23）：非活动任务仍在树里可见，但不参与正推/关键路径/进度汇总。 */
    private boolean active;
    private TaskStatus status;
    private int progress;
    private Long ownerId;
    private List<Long> executorIds;
    private int version;
    private Instant deletedAt;

    private final List<DomainEvent> events = new ArrayList<>();

    /** 供 MyBatis/转换器还原用。业务代码请用 {@link #create}。 */
    protected Task() {
        this.executorIds = new ArrayList<>();
        this.status = TaskStatus.NOT_STARTED;
        this.constraintType = ConstraintType.ASAP;
        this.timeSource = TimeSource.SCHEDULED;
        this.active = true;
        this.duration = Duration.zero();
    }

    private Task(Long planId, TaskId taskId, String name, Long parentId,
                 WbsCode wbsCode, int sortNo) {
        this();
        this.planId = planId;
        this.taskId = taskId;
        this.name = name;
        this.parentId = parentId;
        this.wbsCode = wbsCode;
        this.sortNo = sortNo;
        this.version = 0;
    }

    /**
     * 创建任务。
     *
     * @param taskId 已由 {@code TaskIdGenerator} 取号的业务编号，不可再变
     * @param wbsCode 已由 {@code WbsOrchestrator} 计算好的位置编号
     */
    public static Task create(Long planId, TaskId taskId, String name,
                              Long parentId, WbsCode wbsCode, int sortNo) {
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(wbsCode, "wbsCode");
        if (name == null || name.isBlank()) {
            throw new BusinessException(ErrorCode.E10001, "任务名称不能为空");
        }
        if (name.length() > NAME_MAX_LEN) {
            throw new BusinessException(ErrorCode.E10001,
                "任务名称不能超过 " + NAME_MAX_LEN + " 字");
        }
        if (sortNo < 1) {
            throw new BusinessException(ErrorCode.E30211);
        }
        return new Task(planId, taskId, name.trim(), parentId, wbsCode, sortNo);
    }

    // ------------------------------------------------------------------
    // 结构变更：只改位置，不触发排程（对应 TaskMovedEvent）
    // ------------------------------------------------------------------

    /**
     * 移动到新父节点下的新位置。
     *
     * <p>本方法负责能凭入参判定的两条不变式：
     * <ul>
     *   <li>I-3：子任务必须与父任务同属一个计划</li>
     *   <li>I-4：层级不得超过 8</li>
     * </ul>
     * 而「新父节点是否为自身子孙」（I-5）需要全树信息，落在
     * {@code HierarchyValidator}，不在聚合内判定。
     *
     * @param newParentId     新父任务物理 id；null 表示升为顶级
     * @param newParentPlanId 新父任务所属计划 id；newParentId 为 null 时忽略
     */
    public void moveTo(Long newParentId, Long newParentPlanId, WbsCode newWbsCode, int newSortNo) {
        Objects.requireNonNull(newWbsCode, "newWbsCode");
        if (newSortNo < 1) {
            throw new BusinessException(ErrorCode.E30211);
        }
        if (newParentId != null && !Objects.equals(newParentPlanId, this.planId)) {
            // I-3：跨计划挂载会让日历、权限、编号三个域同时失效，直接拒绝
            throw new BusinessException(ErrorCode.E30201);
        }
        if (newWbsCode.level() > WbsCode.MAX_DEPTH) {
            throw new BusinessException(ErrorCode.E30202, String.valueOf(WbsCode.MAX_DEPTH));
        }
        Long oldParent = this.parentId;
        this.parentId = newParentId;
        this.wbsCode = newWbsCode;
        this.sortNo = newSortNo;
        events.add(new TaskMovedEvent(taskId, oldParent, newParentId, newSortNo,
            ClockSupport.instant()));
    }

    /** WBS 重排专用：只改位置编号，不记录"用户移动"事件，由编排器统一广播。 */
    public void renumber(WbsCode newWbsCode, int newSortNo) {
        Objects.requireNonNull(newWbsCode, "newWbsCode");
        this.wbsCode = newWbsCode;
        this.sortNo = newSortNo;
    }

    // ------------------------------------------------------------------
    // 时间与工期（触发排程重算）
    // ------------------------------------------------------------------

    /**
     * 改计划时间。
     *
     * <p>三条拦截：
     * <ol>
     *   <li>已归档计划不可改（由应用层 {@code Plan} 把关，此处信任调用方已校验）</li>
     *   <li>里程碑的区间必须零长（I-7）</li>
     *   <li>DONE/CANCELLED 任务改时间属高危，要求显式二次确认标记（I-12）</li>
     * </ol>
     *
     * @param confirmFinished 已完工任务改时间时须为 true
     */
    public void changeTime(TimeRange range, ChangeCause cause, boolean confirmFinished) {
        Objects.requireNonNull(range, "range");
        Objects.requireNonNull(cause, "cause");
        if (milestone && !range.isMilestone()) {
            throw new BusinessException(ErrorCode.E30205);
        }
        if (status.isTerminal() && !confirmFinished) {
            throw new BusinessException(ErrorCode.E30208);
        }
        TimeRange before = this.planTime;
        if (range.equals(before)) {
            return;   // 无变化不产生事件，避免重算风暴
        }
        this.planTime = range;
        this.duration = Duration.ofMinutes((int) range.durationMinutes());
        events.add(new TaskTimeChangedEvent(taskId, before, range, cause, ClockSupport.instant()));
    }

    /**
     * 写入重算算出的计划时间，**不动工期**。
     *
     * <p>与 {@link #changeTime} 的区别在于工期：{@code changeTime} 会把工期重置为区间的
     * 自然长度，那是「用户拖了一个框」的语义；级联重算只是把同一份工作量挪到别的时间段，
     * 工期必须保持原值。若用 {@code changeTime} 写回重算结果，每个跨午休的任务的工期
     * 都会被撑成自然长度，工作量凭空变大——这是最容易被忽略、也最难解释的一类偏差。
     *
     * <p>里程碑的区间必须零长（I-7）。其余不变式（层级、汇总归属）不受影响。
     *
     * @param cause 变更成因，用于审计
     */
    public void applySchedule(TimeRange range, ChangeCause cause) {
        Objects.requireNonNull(range, "range");
        Objects.requireNonNull(cause, "cause");
        if (milestone && !range.isMilestone()) {
            throw new BusinessException(ErrorCode.E30205);
        }
        TimeRange before = this.planTime;
        if (range.equals(before)) {
            return;
        }
        this.planTime = range;
        events.add(new TaskTimeChangedEvent(taskId, before, range, cause, ClockSupport.instant()));
    }

    /**
     * 清空计划时间，退回「未排程」状态（撤销首次排程用）。
     *
     * <p>不发 {@code TaskTimeChangedEvent}：那个事件要求 {@code after} 非空，
     * 而这里没有「新时间」可发。这类回退的留痕由撤销变更集承担（谁撤的、撤了哪一步）。
     *
     * <p>工期保留不清：工期是用户输入的工作量，不是排程产物。清掉它会变成
     * 「撤销一次排程，工作量也没了」，用户还得重新填一遍。
     */
    public void clearSchedule() {
        if (this.planTime == null) {
            return;
        }
        this.planTime = null;
    }

    /**
     * 直接改工期（用户填「3 小时」而不是拖拽）。
     *
     * <p>三种情况必须拒绝，且都不能"顺手帮忙修一下"：
     * <ul>
     *   <li>汇总任务（I-6）：工期由子任务算出来，改了就与子任务打架</li>
     *   <li>里程碑（I-7）：里程碑工期恒为 0</li>
     *   <li>时间为 0 但设了工期：说明调用方顺序有误，让它去修调用方</li>
     * </ul>
     */
    public void changeDuration(Duration newDuration, DurationUnit unit) {
        Objects.requireNonNull(newDuration, "newDuration");
        ensureNotSummary("工期");
        if (milestone && !newDuration.isZero()) {
            throw new BusinessException(ErrorCode.E30205);
        }
        Duration before = this.duration;
        if (newDuration.equals(before) && unit == this.durationUnit) {
            return;
        }
        this.duration = newDuration;
        this.durationUnit = unit;
        events.add(new TaskDurationChangedEvent(taskId, before, newDuration, ClockSupport.instant()));
    }

    /** 锁定/解锁时间。锁定后重算跳过该任务（I-11）。 */
    public void lockTime(boolean locked) {
        if (this.timeLocked == locked) {
            return;
        }
        this.timeLocked = locked;
    }

    /** 设置排程约束。ASAP 不允许带日期，其余四种必须带。 */
    public void changeConstraint(ConstraintType type, Instant date) {
        Objects.requireNonNull(type, "type");
        if (type.requiresDate() && date == null) {
            throw new BusinessException(ErrorCode.E10001, "约束类型 " + type + " 必须指定约束时间");
        }
        if (!type.requiresDate() && date != null) {
            throw new BusinessException(ErrorCode.E10001, "ASAP 约束不应指定约束时间");
        }
        this.constraintType = type;
        this.constraintDate = date;
    }

    /**
     * 设置或清除截止日期（需求 V2.0 §4.24）。
     *
     * <p>截止日期与排程约束是两件事：约束管「排程时最晚不得超过」，截止只管「超了要预警」。
     * 因此本方法只写字段，**不动** {@code constraintType/constraintDate}，也不产生事件；
     * 传 null 表示撤销截止日期。
     */
    public void changeDeadline(Instant newDeadline) {
        this.deadline = newDeadline;
    }

    /**
     * 记下「计划时间是人手工定的」（需求 V2.0 §4.26）。
     *
     * <p>只改来源标记与留痕，**不动** {@code timeLocked}：人工是「以此为准」不是「不许动」，
     * 打开锁定会让工期变更不再反映到完成时间，与 §4.26 的语义正好相反。
     *
     * <p>操作人允许为空（内部调用 / 定时任务）：留痕只能记真名，编个 0 号操作人比空着更糟。
     */
    public void markManualTime(Long operatorId) {
        if (operatorId != null && operatorId <= 0) {
            throw new BusinessException(ErrorCode.E10001, "操作人不合法：" + operatorId);
        }
        this.timeSource = TimeSource.MANUAL;
        this.timeSourceBy = operatorId;
        this.timeSourceAt = ClockSupport.instant();
    }

    /** 重算把时间推回推算值后调用：来源退回 SCHEDULED，留痕清空（避免留下过期的人工记录）。 */
    public void markScheduledTime() {
        if (this.timeSource == TimeSource.SCHEDULED && this.timeSourceBy == null
            && this.timeSourceAt == null) {
            return;
        }
        this.timeSource = TimeSource.SCHEDULED;
        this.timeSourceBy = null;
        this.timeSourceAt = null;
    }

    // ------------------------------------------------------------------
    // 实际时间（需求 V2.0 §4.14.2 / Q20：自动打点 + 允许修正）
    // ------------------------------------------------------------------

    /**
     * 自动打点：责任人点「开始」。
     *
     * <p>状态机随之自动推进（未开始/受阻 → 进行中，进度至少 1%），与 §4.14.3
     * 「0% 未开始、1–99% 进行中」一致：只改状态不改进度会留下「进行中但 0%」的自相矛盾数据。
     *
     * <p>已完成的任务不允许重新打点：完成时间与 100% 是一组事实，重开须走
     * {@link #correctActual}（带原因、进审计），而不是悄悄把终态改回去。
     */
    public void recordActualStart(Instant at) {
        Objects.requireNonNull(at, "at");
        ensureNotSummary("实际时间");
        if (status == TaskStatus.DONE) {
            throw new BusinessException(ErrorCode.E30229);
        }
        if (actualFinish != null && at.isAfter(actualFinish)) {
            throw new BusinessException(ErrorCode.E30228);
        }
        this.actualStart = at;
        if (status == TaskStatus.NOT_STARTED || status == TaskStatus.BLOCKED) {
            this.status = TaskStatus.IN_PROGRESS;
        }
        if (status == TaskStatus.IN_PROGRESS && progress < 1) {
            this.progress = 1;
        }
    }

    /**
     * 自动打点：责任人点「完成」。状态推到已完成、进度 100%。
     *
     * <p>没有实际开始也能直接点完成（现实中常有人事后补录）：此时 actualStart 留空，
     * 不拿完成时间去编一个起点——编出来的「实际工期 0 分钟」比空值更难识破。
     */
    public void recordActualFinish(Instant at) {
        Objects.requireNonNull(at, "at");
        ensureNotSummary("实际时间");
        if (status == TaskStatus.CANCELLED) {
            throw new BusinessException(ErrorCode.E10001, "已取消的任务不能记录实际完成");
        }
        if (status == TaskStatus.DONE) {
            throw new BusinessException(ErrorCode.E30229);
        }
        if (actualStart != null && at.isBefore(actualStart)) {
            throw new BusinessException(ErrorCode.E30228);
        }
        this.actualFinish = at;
        this.status = TaskStatus.DONE;
        this.progress = 100;
    }

    /**
     * 人工修正实际开始/完成（Q20：允许修正，修正必填原因并进审计）。
     *
     * <p>传 null 表示清掉该打点；只改时间不动状态——修正是「时间记错了」，
     * 不是「任务又开始了/没做完」。原因的非空校验放在领域里，避免应用层漏判。
     */
    public void correctActual(Instant start, Instant finish, String reason) {
        ensureNotSummary("实际时间");
        if (reason == null || reason.isBlank()) {
            throw new BusinessException(ErrorCode.E30227);
        }
        if (start != null && finish != null && finish.isBefore(start)) {
            throw new BusinessException(ErrorCode.E30228);
        }
        this.actualStart = start;
        this.actualFinish = finish;
    }

    public Instant actualStart() {
        return actualStart;
    }

    public Instant actualFinish() {
        return actualFinish;
    }

    // ------------------------------------------------------------------
    // 汇总标记（由子任务存在性推导，不允许人手工设）
    // ------------------------------------------------------------------

    /**
     * 结构变更后由 {@code DurationAggregator} 调用，根据"是否有子任务"重算。
     * 不对外暴露成用户可调用的命令。
     */
    public void markSummary(boolean value) {
        this.summary = value;
    }

    public boolean isLeaf() {
        return !summary;
    }

    // ------------------------------------------------------------------
    // 基本属性
    // ------------------------------------------------------------------

    public void rename(String newName) {
        if (newName == null || newName.isBlank()) {
            throw new BusinessException(ErrorCode.E10001, "任务名称不能为空");
        }
        if (newName.length() > NAME_MAX_LEN) {
            throw new BusinessException(ErrorCode.E10001,
                "任务名称不能超过 " + NAME_MAX_LEN + " 字");
        }
        this.name = newName.trim();
    }

    public void assignOwner(Long userId) {
        this.ownerId = userId;
    }

    public void setExecutors(List<Long> userIds) {
        this.executorIds = userIds == null ? new ArrayList<>() : new ArrayList<>(userIds);
    }

    public void changeStage(Long stageId) {
        this.stageId = stageId;
    }

    public void changeSystem(Long systemId) {
        this.systemId = systemId;
    }

    public void changeCalendar(Long calendarId) {
        this.calendarId = calendarId;
    }

    /**
     * 推进执行状态。进度与状态的一致性由调用方（应用层）保证，不在此互相推导。
     *
     * <p>汇总任务的进度由子任务按工期加权派生（ProgressAggregator），自身只读（V2.0 §4.14.4）。
     */
    public void changeStatus(TaskStatus newStatus, int newProgress) {
        Objects.requireNonNull(newStatus, "newStatus");
        ensureNotSummary("进度");
        if (newProgress < 0 || newProgress > 100) {
            throw new BusinessException(ErrorCode.E10001, "进度必须在 0–100 之间");
        }
        if (newStatus == TaskStatus.DONE && newProgress != 100) {
            throw new BusinessException(ErrorCode.E10001, "状态为已完成时进度必须为 100");
        }
        this.status = newStatus;
        this.progress = newProgress;
    }

    public void markMilestone(boolean value) {
        if (value && duration != null && !duration.isZero()) {
            throw new BusinessException(ErrorCode.E30205);
        }
        this.milestone = value;
    }

    /** 软删除。真正删除时机由应用层的保留策略决定。 */
    public void markDeleted() {
        this.deletedAt = ClockSupport.instant();
    }

    public boolean isDeleted() {
        return deletedAt != null;
    }

    /**
     * 改动前的统一把关：汇总任务不可直接被改工期/时间。
     * 已发布基线计划的结构性变更由应用层基于 {@code Plan} 状态判断（DD-6）。
     */
    public void ensureEditable(String what) {
        ensureNotSummary(what);
        if (isDeleted()) {
            throw new BusinessException(ErrorCode.E30222);
        }
    }

    private void ensureNotSummary(String what) {
        if (summary) {
            throw new BusinessException(ErrorCode.E30204);
        }
    }

    // ------------------------------------------------------------------
    // 领域事件
    // ------------------------------------------------------------------

    /** 取出并清空本聚合产生的领域事件（应用层在事务提交前调用）。 */
    public List<DomainEvent> pullEvents() {
        if (events.isEmpty()) {
            return List.of();
        }
        List<DomainEvent> copy = List.copyOf(events);
        events.clear();
        return copy;
    }

    public List<DomainEvent> peekEvents() {
        return Collections.unmodifiableList(events);
    }

    // ------------------------------------------------------------------
    // 只读访问器
    // ------------------------------------------------------------------

    public Long id() {
        return id;
    }

    public TaskId taskId() {
        return taskId;
    }

    public Long planId() {
        return planId;
    }

    public Long parentId() {
        return parentId;
    }

    public WbsCode wbsCode() {
        return wbsCode;
    }

    public int sortNo() {
        return sortNo;
    }

    public boolean isSummary() {
        return summary;
    }

    public String name() {
        return name;
    }

    public Long stageId() {
        return stageId;
    }

    public Long systemId() {
        return systemId;
    }

    public TimeRange planTime() {
        return planTime;
    }

    public Duration duration() {
        return duration;
    }

    public DurationUnit durationUnit() {
        return durationUnit;
    }

    public Long calendarId() {
        return calendarId;
    }

    public boolean isMilestone() {
        return milestone;
    }

    public boolean isTimeLocked() {
        return timeLocked;
    }

    public ConstraintType constraintType() {
        return constraintType;
    }

    public TimeSource timeSource() {
        return timeSource == null ? TimeSource.SCHEDULED : timeSource;
    }

    public Long timeSourceBy() {
        return timeSourceBy;
    }

    public Instant timeSourceAt() {
        return timeSourceAt;
    }

    /** 是否活动（需求 4.23）；新建任务默认活动。 */
    public boolean active() {
        return active;
    }

    /**
     * 停用（需求 4.23）：任务仍留在树里可见，但不参与正推/关键路径/进度汇总。
     *
     * <p>幂等：已停用时不改变任何状态。汇总任务不可停用（汇总行是子任务时间的聚合投影，
     * 停用后聚合口径无法解释）；具体理由走 {@code ensureNotSummary}。
     *
     * <p>本方法不改依赖、不重算——停用后后继如何推导（零工期节点语义）由排程器负责。
     */
    public void deactivate() {
        if (!active) {
            return;
        }
        ensureNotSummary("停用");
        this.active = false;
    }

    /**
     * 重新激活（需求 4.23）。幂等：已活动时不改变任何状态。
     *
     * <p>成环校验不在这里：激活只翻标志位、不动依赖边，图结构与停用前完全一致
     * （停用本身也不断边），因此不可能新造出环；若将来改为「激活时恢复被断开的依赖边」
     * 或「停用时删边」，必须回来在这里补成环校验。
     */
    public void activate() {
        this.active = true;
    }

    public Instant constraintDate() {
        return constraintDate;
    }

    /** 截止日期；null 表示未设。 */
    public Instant deadline() {
        return deadline;
    }

    public TaskStatus status() {
        return status;
    }

    public int progress() {
        return progress;
    }

    public Long ownerId() {
        return ownerId;
    }

    public List<Long> executorIds() {
        return Collections.unmodifiableList(executorIds);
    }

    public int version() {
        return version;
    }

    public Instant deletedAt() {
        return deletedAt;
    }

    /** 仅供仓储还原用：把库里的物理主键与版本号灌回来。 */
    public void restoreIdentity(Long id, int version) {
        this.id = id;
        this.version = version;
    }

    /**
     * 从持久化快照还原聚合根。
     *
     * <p>这是除了 {@link #create} 之外的唯一实例化入口，只允许仓储调用。
     * 还原时**不重放校验、不产生领域事件**：库里存的已经是校验过的状态，
     * 再校验一遍会在历史脏数据上炸掉，反而读不出数据。
     */
    public static Task restore(TaskSnapshot s) {
        java.util.Objects.requireNonNull(s, "snapshot");
        Task t = new Task();
        t.id = s.id();
        t.taskId = s.taskId();
        t.planId = s.planId();
        t.parentId = s.parentId();
        t.wbsCode = s.wbsCode();
        t.sortNo = s.sortNo();
        t.summary = s.summary();
        t.name = s.name();
        t.stageId = s.stageId();
        t.systemId = s.systemId();
        t.planTime = s.planTime();
        t.duration = s.duration() == null ? Duration.zero() : s.duration();
        t.durationUnit = s.durationUnit();
        t.calendarId = s.calendarId();
        t.milestone = s.milestone();
        t.timeLocked = s.timeLocked();
        t.constraintType = s.constraintType() == null ? ConstraintType.ASAP : s.constraintType();
        t.constraintDate = s.constraintDate();
        t.deadline = s.deadline();
        t.actualStart = s.actualStart();
        t.actualFinish = s.actualFinish();
        t.timeSource = s.timeSource() == null ? TimeSource.SCHEDULED : s.timeSource();
        t.timeSourceBy = s.timeSourceBy();
        t.timeSourceAt = s.timeSourceAt();
        t.active = s.active();
        t.status = s.status() == null ? TaskStatus.NOT_STARTED : s.status();
        t.progress = s.progress();
        t.ownerId = s.ownerId();
        t.executorIds = s.executorIds() == null ? new ArrayList<>() : new ArrayList<>(s.executorIds());
        t.version = s.version();
        t.deletedAt = s.deletedAt();
        return t;
    }

    /**
     * 脱离副本：复制一份当前状态用于「试算」，原对象不受影响。
     *
     * <p>重算预览需要在不落库的前提下，把种子的新值带进计算里（T-S2-09）。
     * 直接改原对象有两个坏处：
     * <ol>
     *   <li>原对象的「变更前」值被覆盖，撤销就无从下手</li>
     *   <li>仓储若缓存了实例（内存替身就是如此），试算结果会污染下一次读取</li>
     * </ol>
     * 所以复制一份改副本，原对象保持只读。
     *
     * <p>副本不复制领域事件：试算产生的事件没有订阅者，复制过去只是噪音。
     */
    public Task copy() {
        Task c = new Task();
        c.id = this.id;
        c.taskId = this.taskId;
        c.planId = this.planId;
        c.parentId = this.parentId;
        c.wbsCode = this.wbsCode;
        c.sortNo = this.sortNo;
        c.summary = this.summary;
        c.name = this.name;
        c.stageId = this.stageId;
        c.systemId = this.systemId;
        c.planTime = this.planTime;
        c.duration = this.duration;
        c.durationUnit = this.durationUnit;
        c.calendarId = this.calendarId;
        c.milestone = this.milestone;
        c.timeLocked = this.timeLocked;
        c.constraintType = this.constraintType;
        c.constraintDate = this.constraintDate;
        c.timeSource = this.timeSource;
        c.timeSourceBy = this.timeSourceBy;
        c.timeSourceAt = this.timeSourceAt;
        c.status = this.status;
        c.progress = this.progress;
        c.ownerId = this.ownerId;
        c.executorIds = new ArrayList<>(this.executorIds);
        c.version = this.version;
        c.active = this.active;
        c.deletedAt = this.deletedAt;
        c.deadline = this.deadline;
        c.actualStart = this.actualStart;
        c.actualFinish = this.actualFinish;
        return c;
    }
}