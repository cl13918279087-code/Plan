package com.bank.cutplan.application.task;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.application.schedule.DerivedFieldRefresher;
import com.bank.cutplan.schedule.domain.service.WorkingTimeCalculator;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ClockSupport;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditAction;
import com.bank.cutplan.shared.audit.AuditEntry;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.TimeSource;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import com.bank.cutplan.task.domain.service.TaskIdGenerator;
import com.bank.cutplan.task.domain.service.WbsOrchestrator;
import java.time.Instant;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.transaction.annotation.Transactional;

/**
 * 任务结构命令服务（T-S1-09：A-02 新建 / A-03 更新 / A-04 删除）。
 *
 * <p>应用层的职责只有三件事：<b>定顺序</b>、<b>管事务</b>、<b>编排</b>。
 * 校验顺序不可调换（先廉价后昂贵，见详细设计 §7.3）：
 * 计划可编辑 → 父任务存在且同计划 → 层级深度 → 工期合法 → 取号 → 落库 → 重排父层。
 *
 * <p>为什么"取号"排在最后：取号是一次不可回退的 DB 序列调用，
 * 一旦取到号就必然产生空洞。前面任何一步校验失败都应在取号之前拦下。
 */
public class TaskCommandService {

    private final TaskRepository taskRepo;
    private final PlanRepository planRepo;
    private final TaskIdGenerator idGenerator;
    private final WbsOrchestrator orchestrator;
    private final EditLockService lockService;
    private final AuditLogRepository auditLog;
    private final TaskSchedulePorts schedulePorts;

    public TaskCommandService(TaskRepository taskRepo, PlanRepository planRepo,
                              TaskIdGenerator idGenerator, WbsOrchestrator orchestrator,
                              EditLockService lockService, AuditLogRepository auditLog,
                              TaskSchedulePorts schedulePorts) {
        this.schedulePorts = Objects.requireNonNull(schedulePorts, "schedulePorts");
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
        this.planRepo = Objects.requireNonNull(planRepo, "planRepo");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
        this.orchestrator = Objects.requireNonNull(orchestrator, "orchestrator");
        this.lockService = Objects.requireNonNull(lockService, "lockService");
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
    }

    /**
     * 新建任务。
     *
     * @return 新任务的身份信息（A-02 响应体）
     */
    @Transactional
    public TaskCreated create(CreateTaskCommand cmd, Long operatorId) {
        Objects.requireNonNull(cmd, "cmd");
        Plan plan = loadEditablePlan(cmd.planId());

        Task parent = resolveParent(plan, cmd.parentPk());

        int sortNo = taskRepo.countChildren(plan.id(), cmd.parentPk()) + 1;
        WbsCode wbs = parent == null
            ? WbsCode.root(sortNo)
            : parent.wbsCode().child(sortNo);

        // 取号是一次不可回退的序列调用，取到号即产生空洞；
        // 所以工期/时间/约束的合法性必须在取号之前校验完（设计 §7.3 的校验顺序）
        preValidateAttributes(cmd);

        TaskId taskId = isBlank(cmd.manualTaskId())
            ? idGenerator.next(plan.id(), operatorId)
            : idGenerator.assignManual(plan.id(), operatorId, cmd.manualTaskId());

        Task task = Task.create(plan.id(), taskId, cmd.name(), cmd.parentPk(), wbs, sortNo);
        applyNewAttributes(task, cmd);
        taskRepo.save(task);

        // 重排父层：新任务追加在末尾，但同层原有节点可能因历史空洞需要紧凑化
        taskRepo.markSummary(cmd.parentPk(), true);
        reindex(plan.id(), cmd.parentPk());
        // 约束只在新建时可设（更新命令无约束字段），操作人记在这里，检查器才有「谁定的」
        auditConstraintAndLock(task, operatorId, cmd.constraintType() != null, false, false,
            null);
        return new TaskCreated(task.id(), task.taskId().value(), task.wbsCode().value(),
            task.version());
    }

    /**
     * 部分更新（不感知操作人）。
     *
     * <p>没有操作人就不做编辑锁检查——锁是体验优化，缺了操作人不能因此把功能弄挂。
     *
     * <p>本方法也带 {@code @Transactional}：自调用不会重新走代理，
     * 若只有内层方法带注解，从这里进来时事务不会开启。两条路径都标注才安全。
     */
    @Transactional
    public TaskUpdated update(Long taskPk, UpdateTaskCommand cmd) {
        return update(taskPk, cmd, null);
    }

    /**
     * 部分更新。所有字段为 null 表示不改。
     *
     * <p>时间与工期都在同一命令里时，**先应用时间再应用工期**：
     * {@code changeTime} 会按区间重算工期，顺序反过来会被区间值覆盖掉。
     */
    @Transactional
    public TaskUpdated update(Long taskPk, UpdateTaskCommand cmd, Long operatorId) {
        Objects.requireNonNull(cmd, "cmd");
        Task task = loadTask(taskPk);
        Plan plan = loadEditablePlan(task.planId());
        // 别人正持有编辑锁时不许改：这是「体验优化」层的拦截，
        // 目的是别让人白干；真正的底线仍是下面的乐观锁
        lockService.assertNotLockedByOther(taskPk, operatorId == null ? null
            : String.valueOf(operatorId));
        if (task.version() != cmd.version()) {
            // 带上服务端当前快照：前端要靠它渲染「你的值 / 他的值 / 当前值」三列
            throw new BusinessException(ErrorCode.E30220)
                .withData(TaskConflictPayload.of(task, cmd.version()));
        }

        // 人工改时间排在所有字段写入之前：校验（只给一端 / 有前置）失败时不得留半截修改。
        // 复杂度原因也抽成独立方法（update 已到 Checkstyle 圈复杂度上限）
        boolean manualTime = applyManualTime(task, cmd, operatorId);
        if (cmd.name() != null) {
            task.rename(cmd.name());
        }
        if (cmd.durationValue() != null) {
            DurationUnit unit = cmd.durationUnit() == null ? DurationUnit.MINUTE : cmd.durationUnit();
            task.changeDuration(Duration.of(cmd.durationValue(), unit), unit);
            // 人工指定的时间是「以此为准」（需求 4.26）：工期变了开始不动，完成时间跟着走。
            // 不跟随的话，任务的工期与起止区间互相矛盾，而重算又会绕过它
            followManualFinish(task, plan);
        }
        if (cmd.ownerId() != null) {
            task.assignOwner(cmd.ownerId());
        }
        if (cmd.stageId() != null) {
            task.changeStage(cmd.stageId());
        }
        if (cmd.systemId() != null) {
            task.changeSystem(cmd.systemId());
        }
        if (cmd.timeLocked() != null) {
            task.lockTime(cmd.timeLocked());
        }
        // 截止日期（需求 4.24）：独立于排程约束，只写字段不动约束/排程/事件
        boolean deadlineChanged = cmd.deadline() != null;
        if (deadlineChanged) {
            task.changeDeadline(cmd.deadline());
        }

        taskRepo.save(task);
        auditConstraintAndLock(task, operatorId, manualTime, cmd.timeLocked() != null,
            manualTime, deadlineAuditValue(deadlineChanged));
        return new TaskUpdated(task.id(), task.wbsCode().value(), task.version(), task.planId());
    }

    /**
     * 人工改时间入口（需求 V2.0 §4.26）：转 MSO 约束 + 标 MANUAL + 留痕，
     * **不**打开 timeLocked——锁定是「不许动」，人工是「以此为准，重算冲突要提示」。
     *
     * <p>三种输入走三条路：两端都给 → 校验后改期；只给一端 → 漏传，E30225 拒绝
     * （不是"部分更新"，不能猜）；两端都没给 → 不动，返回 false。
     *
     * <p>干嘛要在改期之前先判前置：口径（陈黎 2026-12-27 决策 ②，S-13e 修 L-88）规定
     * 有前置依赖的任务时间一律由依赖推算，人工指定/拖拽直接拒绝（E30230）。
     * 拒绝而不是静默覆盖——界面拖拽必须给出可见原因，否则用户以为改成功了，
     * 下次重算又被打回去。
     *
     * @return 是否发生了人工改期（审计按它决定要不要记 constraint/timeSource 两个键）
     */
    private boolean applyManualTime(Task task, UpdateTaskCommand cmd, Long operatorId) {
        boolean both = cmd.planStart() != null && cmd.planFinish() != null;
        if (!both && cmd.planStart() == null && cmd.planFinish() == null) {
            return false;
        }
        if (!both) {
            throw new BusinessException(ErrorCode.E30225);
        }
        rejectManualTimeWithPredecessor(task);
        task.changeTime(TimeRange.of(cmd.planStart(), cmd.planFinish()),
            ChangeCause.MANUAL, cmd.confirmFinished());
        task.changeConstraint(ConstraintType.MSO, cmd.planStart());
        task.markManualTime(operatorId);
        return true;
    }

    /**
     * 有前置依赖的任务不接受人工时间（§4.26 口径，S-13e / 修 L-88）。
     *
     * <p>只挡住「人工指定起止」这一条路：工期与其它字段照旧可改，
     * 改完后由重算按前置推算。无前置（含摘要任务与首层任务）仍允许人工钉时间，
     * 那是计划编制里唯一合理的入口。
     */
    private void rejectManualTimeWithPredecessor(Task task) {
        // S-109：只有「前置仍在册」的入边才算数。库存里的孤儿边（前置已软删或已不存在）
        // 在甘特与排程里一律被丢弃，若这里仍按它拒 E30230，用户会收到「有前置依赖」
        // 却一条前置也看不见。
        boolean hasAlivePredecessor = schedulePorts.depRepo()
            .findBySuccessor(task.planId(), task.id()).stream()
            .anyMatch(dep -> taskRepo.findById(dep.predecessorId())
                .filter(pred -> !pred.isDeleted()).isPresent());
        if (hasAlivePredecessor) {
            throw new BusinessException(ErrorCode.E30230);
        }
    }

    /**
     * 人工时间任务改工期后重算完成时刻（§4.26）。
     *
     * <p>只对 {@code MANUAL} 且已排期的非里程碑任务生效：推算值的任务由重算重排，
     * 里程碑是零长节点（零工期语义随 S-16 统一处理）。日历时钟与重算/撤销共用同一口径，
     * 否则跨午休的工期会按自然时长算出「12:10 完工」这种不存在的时刻。
     */
    private void followManualFinish(Task task, Plan plan) {
        if (task.timeSource() != TimeSource.MANUAL || task.planTime() == null
            || task.isMilestone() || task.duration() == null) {
            return;
        }
        TimeRange range = task.planTime();
        WorkingTimeCalculator clock = DerivedFieldRefresher.buildClock(plan, schedulePorts.calendarRepo());
        Instant finish = clock.addWorking(range.start(),
            java.time.Duration.ofMinutes(task.duration().minutes()), task.calendarId());
        task.applySchedule(TimeRange.of(range.start(), finish), ChangeCause.MANUAL);
    }

    /**
     * 显式清空任务截止日期（需求 V2.0 · 4.24，切片 S-14e，补 L-89）。
     *
     * <p>PATCH 的 null 表示「本次不改」，清空是一个显式动作、必须有专门入口——
     * 否则「传了 null 就是想清空」与「没传这个字段」在协议上无法区分。
     * 只写字段并留痕（{@code after_data.deadline=cleared}），不动约束、排程与时间来源；
     * 本来就是空时是无副作用的空操作（不保存、不写审计），乐观锁照旧校验。
     */
    @Transactional
    public TaskUpdated clearDeadline(Long taskPk, int version, Long operatorId) {
        Task task = loadTask(taskPk);
        loadEditablePlan(task.planId());
        lockService.assertNotLockedByOther(taskPk, operatorId == null ? null
            : String.valueOf(operatorId));
        if (task.version() != version) {
            throw new BusinessException(ErrorCode.E30220)
                .withData(TaskConflictPayload.of(task, version));
        }
        if (task.deadline() == null) {
            return new TaskUpdated(task.id(), task.wbsCode().value(), task.version(), task.planId());
        }
        task.changeDeadline(null);
        taskRepo.save(task);
        auditConstraintAndLock(task, operatorId, false, false, false, "cleared");
        return new TaskUpdated(task.id(), task.wbsCode().value(), task.version(), task.planId());
    }

    /**
     * 停用/激活任务（需求 4.23，切片 S-16c）。
     *
     * <p>门禁沿用 A-03：计划可结构化变更 → 编辑锁（别人持锁时不让人白干）→ 乐观锁版本。
     * 状态本来就等于目标值时是幂等空操作：不保存、不写审计、版本不变。
     *
     * <p><b>激活触发重算的口径</b>：本系统的重算是 A-10/A-11 两段式（预览出令牌 → 用户确认
     * 冲突后再落库），服务端不能静默替用户接受冲突，所以激活成功的响应带
     * {@code rescheduleRequired=true}，由前端按标准重算流程对该任务取种子跑预览。
     * 停用不需要重算：零工期语义只在「原本参与排程」的任务上产生约束，停用只是让它退出推导
     * （后继按零工期节点紧跟原位置，见 S-16b）。
     *
     * <p><b>成环校验为何不在这里</b>：停用不断边、激活不恢复边，图结构与操作前完全一致，
     * 所以激活不可能新造出环（若将来改方案 ①「停用断边」须回来补 CycleDetector 校验）。
     */
    @Transactional
    public TaskActiveResult setActive(Long taskPk, int version, boolean active, Long operatorId) {
        Task task = loadTask(taskPk);
        loadEditablePlan(task.planId());
        lockService.assertNotLockedByOther(taskPk, operatorId == null ? null
            : String.valueOf(operatorId));
        if (task.version() != version) {
            throw new BusinessException(ErrorCode.E30220)
                .withData(TaskConflictPayload.of(task, version));
        }
        if (task.active() == active) {
            return new TaskActiveResult(task.id(), task.wbsCode().value(), task.version(),
                task.planId(), active, false);
        }
        if (active) {
            task.activate();
        } else {
            task.deactivate();
        }
        taskRepo.save(task);
        auditActive(task, operatorId, active);
        return new TaskActiveResult(task.id(), task.wbsCode().value(), task.version(),
            task.planId(), active, active);
    }

    /**
     * 实际时间入口（需求 4.14.2 / Q20：自动打点 + 允许修正，切片 S-15b）。
     *
     * <p>三种动作共用一个入口：{@code START}/{@code FINISH} 用服务端时钟自动打点
     * （客户端时间不可信），{@code CORRECT} 走带原因的修正（原因必填在领域层判，E30227）。
     * 乐观锁与编辑锁同 A-03 口径：版本过期先于任何写入被拦（E30220），不静默覆盖别人的打点。
     */
    @Transactional
    public TaskUpdated applyActual(Long taskPk, ActualTimeCommand cmd, Long operatorId) {
        Objects.requireNonNull(cmd, "cmd");
        Objects.requireNonNull(cmd.kind(), "kind");
        Task task = loadTask(taskPk);
        loadEditablePlan(task.planId());
        lockService.assertNotLockedByOther(taskPk, operatorId == null ? null
            : String.valueOf(operatorId));
        if (task.version() != cmd.version()) {
            throw new BusinessException(ErrorCode.E30220)
                .withData(TaskConflictPayload.of(task, cmd.version()));
        }
        Map<String, Object> after = new LinkedHashMap<>();
        switch (cmd.kind()) {
            case START -> {
                Instant at = ClockSupport.instant();
                task.recordActualStart(at);
                after.put("actualStart", at.toString());
            }
            case FINISH -> {
                Instant at = ClockSupport.instant();
                task.recordActualFinish(at);
                after.put("actualFinish", at.toString());
            }
            case CORRECT -> {
                task.correctActual(cmd.actualStart(), cmd.actualFinish(), cmd.reason());
                after.put("actualStart", instantText(cmd.actualStart()));
                after.put("actualFinish", instantText(cmd.actualFinish()));
                after.put("reason", cmd.reason());
            }
            default -> throw new IllegalStateException("unreachable: " + cmd.kind());
        }
        taskRepo.save(task);
        auditActual(task, operatorId, after);
        return new TaskUpdated(task.id(), task.wbsCode().value(), task.version(), task.planId());
    }

    private static String instantText(Instant at) {
        return at == null ? "" : at.toString();
    }

    /** 停用/激活留痕（S-16c）：无操作人不写，口径同 {@link #auditActual}。 */
    private void auditActive(Task task, Long operatorId, boolean active) {
        if (operatorId == null || operatorId <= 0) {
            return;
        }
        auditLog.write(new AuditEntry(task.planId(), AuditAction.TASK_CHANGE, "TASK",
            String.valueOf(task.id()), Map.of(), Map.of("active", String.valueOf(active)),
            operatorId, AuditEntry.RESULT_SUCCESS));
    }

    /** 实际时间打点/修正的审计：无操作人不写（同 {@link #auditConstraintAndLock} 口径）。 */
    private void auditActual(Task task, Long operatorId, Map<String, Object> after) {
        if (operatorId == null || operatorId <= 0) {
            return;
        }
        auditLog.write(new AuditEntry(task.planId(), AuditAction.TASK_CHANGE, "TASK",
            String.valueOf(task.id()), Map.of(), after, operatorId, AuditEntry.RESULT_SUCCESS));
    }

    /**
     * 删除任务及其整棵子树（软删）。
     *
     * @return 受影响（被软删）的任务数
     */
    @Transactional
    public int delete(Long taskPk) {
        Task task = loadTask(taskPk);
        Plan plan = loadEditablePlan(task.planId());
        if (task.wbsCode() == null) {
            throw new BusinessException(ErrorCode.E30207, "wbs_code 为空");
        }
        String prefix = task.wbsCode().value();
        // S-100：子树主键必须在软删**之前**取（findSubtree 带 deleted_at IS NULL），
        // 而 dependency 表没有软删列——不清理就留下孤儿子边：
        // 后继任务此后人工指定时间永远撞 E30230「有前置依赖」，界面却一条前置都看不到，
        // 也删不掉（依赖列表按两端在册过滤）。清理在册子树的两端边，无撤销路径故不损可还原性。
        Set<Long> removedPks = new HashSet<>();
        removedPks.add(task.id());
        for (Task node : taskRepo.findSubtree(plan.id(), task.wbsCode().prefix())) {
            removedPks.add(node.id());
        }
        int affected = taskRepo.markDeletedSubtree(plan.id(), prefix);
        schedulePorts.depRepo().deleteByTaskIds(plan.id(), removedPks);
        reindex(plan.id(), task.parentId());
        return affected;
    }

    /** 截止日期审计口径：只在真改了/真清了时写，没动就是 null（不占分支）。 */
    private static String deadlineAuditValue(boolean changed) {
        return changed ? "changed" : null;
    }

    /**
     * 约束/锁定谁定的，只能靠审计回溯（{@code sch_task} 无操作人列），检查器据此回填
     * 「约束操作人 / 锁定人」（需求 4.15.1，切片 S-08e）。
     *
     * <p>无操作人（内部调用 / 定时任务）时不写：{@code AuditEntry} 不允许 operatorId ≤ 0，
     * 编一个 0 号操作人比不写更糟——检查器会显示「0 号定的」。
     * 只写 {@code after_data} 的键，值不落人名，避免把可变字段当历史快照。
     */
    private void auditConstraintAndLock(Task task, Long operatorId, boolean constraintChanged,
                                       boolean lockChanged, boolean manualTime,
                                       String deadlineValue) {
        if (operatorId == null || operatorId <= 0
            || (!constraintChanged && !lockChanged && !manualTime && deadlineValue == null)) {
            return;
        }
        Map<String, Object> after = new LinkedHashMap<>();
        if (constraintChanged) {
            after.put("constraint", "changed");
        }
        if (manualTime) {
            // 人工改时间同样算「约束变更」（转 MSO），来源标记一并留痕（§4.26 谁定的）
            after.put("timeSource", "manual");
        }
        if (lockChanged) {
            after.put("timeLocked", "changed");
        }
        if (deadlineValue != null) {
            after.put("deadline", deadlineValue);
        }
        auditLog.write(new AuditEntry(task.planId(), AuditAction.TASK_CHANGE, "TASK",
            String.valueOf(task.id()), Map.of(), after, operatorId, AuditEntry.RESULT_SUCCESS));
    }

    // ------------------------------------------------------------------

    private Plan loadEditablePlan(Long planId) {
        Plan plan = planRepo.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        plan.ensureStructuralChangeAllowed();
        return plan;
    }

    private Task loadTask(Long taskPk) {
        if (taskPk == null) {
            throw new BusinessException(ErrorCode.E30222);
        }
        return taskRepo.findById(taskPk)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30222));
    }

    /** 父任务必须存在、同计划、非里程碑，且挂上去不超过 8 层。 */
    private Task resolveParent(Plan plan, Long parentPk) {
        if (parentPk == null) {
            return null;
        }
        Task parent = loadTask(parentPk);
        if (!Objects.equals(parent.planId(), plan.id())) {
            throw new BusinessException(ErrorCode.E30201);
        }
        if (parent.isMilestone()) {
            throw new BusinessException(ErrorCode.E30209);
        }
        int newLevel = parent.wbsCode().level() + 1;
        if (newLevel > WbsCode.MAX_DEPTH) {
            throw new BusinessException(ErrorCode.E30202, String.valueOf(WbsCode.MAX_DEPTH));
        }
        return parent;
    }

    /** 取号前的廉价校验：只做纯计算，不碰仓储。 */
    private void preValidateAttributes(CreateTaskCommand cmd) {
        if (cmd.name() == null || cmd.name().isBlank()) {
            throw new BusinessException(ErrorCode.E10001, "任务名称不能为空");
        }
        if (cmd.name().length() > Task.NAME_MAX_LEN) {
            throw new BusinessException(ErrorCode.E10001,
                "任务名称不能超过 " + Task.NAME_MAX_LEN + " 字");
        }
        boolean hasStart = cmd.planStart() != null;
        boolean hasFinish = cmd.planFinish() != null;
        if (hasStart != hasFinish) {
            throw new BusinessException(ErrorCode.E30225);
        }
        if (hasStart) {
            TimeRange.of(cmd.planStart(), cmd.planFinish());
        }
        if (cmd.durationValue() != null) {
            DurationUnit unit = cmd.durationUnit() == null ? DurationUnit.MINUTE : cmd.durationUnit();
            Duration duration = Duration.of(cmd.durationValue(), unit);
            if (cmd.milestone() && !duration.isZero()) {
                throw new BusinessException(ErrorCode.E30205);
            }
        }
        ConstraintType type = cmd.constraintType() == null ? ConstraintType.ASAP : cmd.constraintType();
        if (type.requiresDate() && cmd.constraintDate() == null) {
            throw new BusinessException(ErrorCode.E10001,
                "约束类型 " + type + " 必须指定约束时间");
        }
        if (!type.requiresDate() && cmd.constraintDate() != null) {
            throw new BusinessException(ErrorCode.E10001, "ASAP 约束不应指定约束时间");
        }
    }

    private void applyNewAttributes(Task task, CreateTaskCommand cmd) {
        if (cmd.milestone()) {
            task.markMilestone(true);
        }
        if (cmd.durationValue() != null) {
            DurationUnit unit = cmd.durationUnit() == null ? DurationUnit.MINUTE : cmd.durationUnit();
            task.changeDuration(Duration.of(cmd.durationValue(), unit), unit);
        }
        if (cmd.planStart() != null && cmd.planFinish() != null) {
            task.changeTime(TimeRange.of(cmd.planStart(), cmd.planFinish()),
                ChangeCause.MANUAL, false);
        } else if (cmd.planStart() != null || cmd.planFinish() != null) {
            throw new BusinessException(ErrorCode.E30225);
        }
        if (cmd.stageId() != null) {
            task.changeStage(cmd.stageId());
        }
        if (cmd.systemId() != null) {
            task.changeSystem(cmd.systemId());
        }
        if (cmd.ownerId() != null) {
            task.assignOwner(cmd.ownerId());
        }
        task.setExecutors(cmd.executorIds());
        task.changeConstraint(cmd.constraintType() == null ? ConstraintType.ASAP
            : cmd.constraintType(), cmd.constraintDate());
    }

    /** 重排指定父节点下的位置；null 父表示顶级，用允许 null 的集合承载。 */
    private void reindex(Long planId, Long parentPk) {
        Set<Long> parents = new HashSet<>(Collections.singletonList(parentPk));
        orchestrator.reindex(planId, parents);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /** A-02 响应载体。 */
    public record TaskCreated(Long taskPk, String taskId, String wbsCode, int version) {
    }

    /** A-03 响应载体。 */
    public record TaskUpdated(Long taskPk, String wbsCode, int version, Long planId) {
    }

    /** 停用/激活响应载体（S-16c）：{@code rescheduleRequired} 只在真激活时置 true。 */
    public record TaskActiveResult(Long taskPk, String wbsCode, int version, Long planId,
                                   boolean active, boolean rescheduleRequired) {
    }
}
