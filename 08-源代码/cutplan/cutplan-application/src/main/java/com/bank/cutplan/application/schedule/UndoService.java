package com.bank.cutplan.application.schedule;

import com.bank.cutplan.schedule.domain.model.ChangeItem;
import com.bank.cutplan.schedule.domain.model.ChangeSet;
import com.bank.cutplan.schedule.domain.model.PreviewItem;
import com.bank.cutplan.schedule.domain.model.UndoTicket;
import com.bank.cutplan.schedule.domain.repository.ChangeSetRepository;
import com.bank.cutplan.schedule.domain.repository.PreviewStore;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditAction;
import com.bank.cutplan.shared.audit.AuditEntry;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.repository.ScheduleUpdate;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;

/**
 * 多级撤销服务（T-S2-11：A-12 预览 + A-12b 提交）。
 *
 * <p>分两步走（设计 §5.6.2）：先取预览（只读），再提交确认（写入）。
 * 不提供「一键静默回退」——回退的是整个计划的最近一步，用户必须知道自己在
 * 回退谁的、什么改动。
 *
 * <p>四条业务规则（均为 2026-12-12 业务确认）：
 * <ol>
 *   <li>撤销的是「最近一步变更」，不是「我自己的上一步」：撤销栈按计划维度全局维护</li>
 *   <li>回退生成新的变更记录，不删除原记录，审计链只增不改</li>
 *   <li>目标步之后若已有他人变更，仍可回退，但必须提示「之后还有 N 次修订」</li>
 *   <li>步数以 {@code undo.max_steps} 为准（默认 20），超出窗口的历史不再可撤销</li>
 * </ol>
 *
 * <p>第 4 条的实现要点：可撤销窗口按「原始变更集（cause≠UNDO）的倒数第 N 个」算，
 * 而不是按「还没被撤销的有几个」算。后者会随回退一起滑动，永远触发不了上限。
 */
// 不能标 final：Spring 用 CGLIB 生成子类做代理（事务/审计切面），final 会让启动失败。
// 构造器校验抛异常的 CT_CONSTRUCTOR_THROW 在排除清单里单独说明。
public class UndoService {

    /** 令牌用途前缀，与重算预览的令牌互不干扰。 */
    private static final String UNDO_SCOPE_PREFIX = "undo:";

    private static final String TOKEN_PREFIX = "pv_";

    private static final int TOKEN_RANDOM_LENGTH = 16;

    private final ChangeSetRepository changeSetRepo;
    private final TaskRepository taskRepo;
    private final PreviewStore<UndoTicket> ticketStore;
    private final AuditLogRepository auditLog;
    private final DerivedFieldRefresher derivedRefresher;
    private final int maxSteps;
    private final Duration previewTtl;

    public UndoService(ChangeSetRepository changeSetRepo, TaskRepository taskRepo,
                       PreviewStore<UndoTicket> ticketStore, AuditLogRepository auditLog,
                       DerivedFieldRefresher derivedRefresher,
                       int maxSteps, Duration previewTtl) {
        this.changeSetRepo = Objects.requireNonNull(changeSetRepo, "changeSetRepo");
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
        this.ticketStore = Objects.requireNonNull(ticketStore, "ticketStore");
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
        this.derivedRefresher = Objects.requireNonNull(derivedRefresher, "derivedRefresher");
        if (maxSteps < 1) {
            throw new IllegalArgumentException("undo.max_steps 必须 >= 1，实际 " + maxSteps);
        }
        this.maxSteps = maxSteps;
        this.previewTtl = Objects.requireNonNull(previewTtl, "previewTtl");
    }

    /**
     * 撤销预览（A-12）：只读，告诉用户将要回退什么。
     *
     * @param planId 计划主键
     * @return 预览内容与 3 分钟有效的确认令牌
     */
    public UndoPreview preview(Long planId, Long operatorId) {
        Objects.requireNonNull(planId, "planId");
        ChangeSet target = findUndoTarget(planId);
        UndoTicket ticket = buildTicket(planId, target);
        String token = newToken();
        ticketStore.put(scopeOf(planId), token, ticket, previewTtl);
        return new UndoPreview(target.id(), token, (int) previewTtl.toSeconds(),
            target.operatorId(), target.createdAt(), target.cause(), target.summary(),
            ticket.items(), ticket.affectedTaskPks().size(),
            changeSetRepo.countAfter(planId, target.id()));
    }

    /**
     * 执行回退（A-12b）。
     *
     * <p>四个必做动作：取回令牌 → 二次确认 → 逐条乐观锁校验 → 单事务写回并生成新变更集。
     *
     * @param planId       计划主键
     * @param previewToken 预览令牌
     * @param changeSetId  被撤销的变更集主键（必须与预览一致）
     * @param confirmed    用户是否已确认
     * @param operatorId   操作人
     */
    @Transactional(rollbackFor = Exception.class, timeout = 10)
    public UndoResult undo(Long planId, String previewToken, Long changeSetId, boolean confirmed,
                           Long operatorId) {
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(previewToken, "previewToken");
        if (operatorId == null || operatorId <= 0) {
            throw new BusinessException(ErrorCode.E10001, "操作人不能为空");
        }
        if (!confirmed) {
            throw new BusinessException(ErrorCode.E30411);
        }

        UndoTicket ticket = ticketStore.take(scopeOf(planId), previewToken)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30410));
        if (changeSetId == null || !changeSetId.equals(ticket.changeSetId())) {
            throw new BusinessException(ErrorCode.E30412);
        }

        ChangeSet original = changeSetRepo.findById(ticket.changeSetId())
            .orElseThrow(() -> new BusinessException(ErrorCode.E30404));
        Map<Long, Task> current = loadTasks(ticket.affectedTaskPks());
        assertVersionsUnchanged(ticket, current);

        List<ScheduleUpdate> updates = buildUndoUpdates(ticket, current);
        if (!updates.isEmpty()) {
            int affected = taskRepo.updateScheduleBatch(updates, operatorId);
            if (affected != updates.size()) {
                // 库里的版本已经不是原变更后的版本：有人在这期间改过，整批回滚
                throw new BusinessException(ErrorCode.E30403, "有任务已被他人修改，无法撤销");
            }
        }

        // S-03b / L-83：撤销只回写时间与工期，派生字段（is_critical/total_float）留在撤销前的值
        // 会污染甘特标红与关键路径筛选，必须按落库后的真实时间重算（与重算路径同一口径）
        derivedRefresher.refresh(planId, operatorId);

        Map<Long, Integer> afterVersions = new LinkedHashMap<>();
        for (Long pk : ticket.affectedTaskPks()) {
            Task task = current.get(pk);
            afterVersions.put(pk, task == null ? 0 : task.version() + 1);
        }
        ChangeSet undoSet = ChangeSet.reversal(original, operatorId, afterVersions);
        changeSetRepo.save(undoSet);
        changeSetRepo.markUndone(ticket.changeSetId(), undoSet.id());
        auditLog.write(buildAudit(planId, original, undoSet, ticket, operatorId));

        return new UndoResult(undoSet.id(), ticket.changeSetId(),
            ticket.affectedTaskPks().size(), ticket.items().size());
    }

    // ------------------------------------------------------------------
    // 撤销栈
    // ------------------------------------------------------------------

    /**
     * 找出当前可撤销的那一步。
     *
     * @throws BusinessException 没有可撤销的变更（E30404）或已超出可撤销步数（E30402）
     */
    private ChangeSet findUndoTarget(Long planId) {
        Optional<ChangeSet> top = changeSetRepo.findUndoableTop(planId);
        if (top.isEmpty()) {
            throw new BusinessException(ErrorCode.E30404);
        }
        List<ChangeSet> originals = changeSetRepo.findRecentOriginals(planId, maxSteps + 1);
        if (!inUndoWindow(originals, top.get())) {
            throw new BusinessException(ErrorCode.E30402, String.valueOf(maxSteps));
        }
        return top.get();
    }

    /**
     * 目标是否落在可撤销窗口内。
     *
     * <p>窗口 = 最近 {@code maxSteps} 个原始变更集。{@code originals} 只取了
     * {@code maxSteps + 1} 个（升序），所以：取不满说明全部在窗口内；
     * 取满了则最早的那一个已经出窗口。
     */
    private boolean inUndoWindow(List<ChangeSet> originals, ChangeSet target) {
        if (originals.size() <= maxSteps) {
            return true;
        }
        int windowStart = originals.size() - maxSteps;
        for (int i = windowStart; i < originals.size(); i++) {
            if (originals.get(i).id().equals(target.id())) {
                return true;
            }
        }
        return false;
    }

    /** 凭据：变更集主键、要写回的旧值、校验用的版本号。 */
    private UndoTicket buildTicket(Long planId, ChangeSet target) {
        Map<Long, Task> tasks = loadTasks(target.affectedTaskPks());
        List<PreviewItem> items = new ArrayList<>();
        Map<Long, Integer> baseVersions = new LinkedHashMap<>();
        for (ChangeItem item : target.items()) {
            Task task = tasks.get(item.taskPk());
            String taskId = task == null ? null : task.taskId().value();
            items.add(new PreviewItem(item.taskPk(), taskId, item.field(),
                item.beforeValue(), item.afterValue()));
            baseVersions.put(item.taskPk(), item.afterVersion());
        }
        return new UndoTicket(planId, target.id(), items, baseVersions, Instant.now());
    }

    // ------------------------------------------------------------------
    // 写回
    // ------------------------------------------------------------------

    private Map<Long, Task> loadTasks(List<Long> pks) {
        Map<Long, Task> tasks = new LinkedHashMap<>();
        for (Task task : taskRepo.findByIds(pks)) {
            tasks.put(task.id(), task);
        }
        return tasks;
    }

    /**
     * 版本校验：任务当前版本必须仍是「原变更之后的版本」。
     *
     * <p>不一致说明原变更之后有人动过这个任务。强行回退会把人家的新决定抹掉，
     * 这不是「合并」，是覆盖。
     */
    private void assertVersionsUnchanged(UndoTicket ticket, Map<Long, Task> current) {
        for (Long pk : ticket.affectedTaskPks()) {
            Task task = current.get(pk);
            if (task == null) {
                throw new BusinessException(ErrorCode.E30403, "有任务已被删除，无法撤销");
            }
            Integer expected = ticket.baseVersions().get(pk);
            if (expected == null || task.version() != expected) {
                throw new BusinessException(ErrorCode.E30403, "有任务已被他人修改，无法撤销");
            }
        }
    }

    /**
     * 组装回退要写回的行：把每个字段写回它在这笔变更**之前**的值。
     *
     * <p>「这一项没出现在变更集里」与「这一项的值是 null」必须分清：
     * 前者表示不动它，后者表示「本来就没有这个值」（首次排程的任务），
     * 回退时要把计划时间清空。
     */
    private List<ScheduleUpdate> buildUndoUpdates(UndoTicket ticket, Map<Long, Task> current) {
        Map<Long, FieldValue> starts = new LinkedHashMap<>();
        Map<Long, FieldValue> finishes = new LinkedHashMap<>();
        Map<Long, Integer> durations = new LinkedHashMap<>();
        for (PreviewItem item : ticket.items()) {
            switch (item.field()) {
                case PLAN_START -> starts.put(item.taskPk(),
                    new FieldValue(true, parseInstant(item.before())));
                case PLAN_FINISH -> finishes.put(item.taskPk(),
                    new FieldValue(true, parseInstant(item.before())));
                case DURATION_MINUTES -> durations.put(item.taskPk(), parseInteger(item.before()));
                default -> {
                    // 枚举里没有第四种字段
                }
            }
        }
        List<Long> pks = new ArrayList<>(ticket.affectedTaskPks());
        Collections.sort(pks);
        List<ScheduleUpdate> updates = new ArrayList<>();
        for (Long pk : pks) {
            Task task = current.get(pk);
            if (task == null) {
                continue;
            }
            Instant start = resolve(starts.get(pk), task, true);
            Instant finish = resolve(finishes.get(pk), task, false);
            if (start == null && finish == null) {
                // 旧值是 null：这一段在首次排程之前，撤销要把它退回「未排程」（L-81）。
                // 原先这里 continue 掉整行，于是撤销报成功、时间还在——比报错更糟。
                updates.add(ScheduleUpdate.clearing(pk, task.version()));
            } else if (start == null || finish == null) {
                // 只有一端是 null 属于数据自相矛盾：宁可让这一批全不写并报冲突，
                // 也不要挑一端去写，那会造出一个「开始晚于完成」的任务
                throw new BusinessException(ErrorCode.E30403, "有任务的计划时间不完整，无法撤销");
            } else {
                updates.add(new ScheduleUpdate(pk, start, finish, durations.get(pk),
                    task.version()));
            }
        }
        return updates;
    }

    /** 变更集里没有这一项就保持任务当前值；有这一项就写回它的旧值（可能是 null）。 */
    private static Instant resolve(FieldValue field, Task task, boolean startSide) {
        if (field != null && field.present()) {
            return field.value();
        }
        if (task.planTime() == null) {
            return null;
        }
        return startSide ? task.planTime().start() : task.planTime().finish();
    }

    // ------------------------------------------------------------------
    // 审计
    // ------------------------------------------------------------------

    private AuditEntry buildAudit(Long planId, ChangeSet original, ChangeSet undoSet,
                                  UndoTicket ticket, long operatorId) {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("changeSetId", original.id());
        before.put("summary", original.summary());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("undoChangeSetId", undoSet.id());
        after.put("items", ticket.items().size());
        return new AuditEntry(planId, AuditAction.UNDO, "CHANGE_SET",
            String.valueOf(original.id()), before, after, operatorId, AuditEntry.RESULT_SUCCESS);
    }

    // ------------------------------------------------------------------
    // 令牌
    // ------------------------------------------------------------------

    private static String newToken() {
        String random = UUID.randomUUID().toString().replace("-", "");
        return TOKEN_PREFIX + random.substring(0, TOKEN_RANDOM_LENGTH);
    }

    private static String scopeOf(Long planId) {
        return UNDO_SCOPE_PREFIX + planId;
    }

    private static Instant parseInstant(String raw) {
        return raw == null || raw.isBlank() ? null : Instant.parse(raw);
    }

    private static Integer parseInteger(String raw) {
        return raw == null || raw.isBlank() ? null : Integer.valueOf(raw.trim());
    }

    /**
     * 字段的新值。
     *
     * @param present 这一项是否出现在变更集里
     * @param value   旧值；{@code null} 表示「本来就没有这个值」
     */
    private record FieldValue(boolean present, Instant value) {
    }
}
