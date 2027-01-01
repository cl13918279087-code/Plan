package com.bank.cutplan.task.domain.service;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.repository.TaskIdSequenceRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import com.bank.cutplan.task.domain.repository.TaskIdVoidRepository;
import java.util.Objects;

/**
 * 任务编号生成器：{@code task_id} 的唯一发号处。
 *
 * <p>两条硬规则：
 * <ol>
 *   <li><b>取号必走 DB 序列</b>。事务回滚不回退序列，宁可跳号不可重号。</li>
 *   <li><b>作用域固定 GLOBAL</b>（DD-1）。全部计划共用一个序列，
 *       不按批次重置——否则同号在不同批次含义不同，跨批次追溯必带批次号，
 *       对外导出与对接全要改。</li>
 * </ol>
 */
public class TaskIdGenerator {

    /** 编号池上限。到顶不是"提示"，而是必须停业务扩容的硬故障。 */
    public static final long MAX_SEQ = TaskId.MAX_SEQ;

    /**
     * 一次手工指定最多能推进的号数（S-101）。
     *
     * <p>空洞需逐号登记作废（一行一次 {@code nextval} + 一次单行 {@code INSERT}），
     * 无上限时一次合法输入即可写爆作废表并把序列推到 {@link #MAX_SEQ}，
     * 此后全系统自动发号全部失败（编号池被永久耗尽）。
     */
    public static final long MAX_MANUAL_SPAN = 1000L;

    private final TaskIdSequenceRepository sequenceRepo;
    private final TaskIdVoidRepository voidRepo;
    private final TaskRepository taskRepo;

    public TaskIdGenerator(TaskIdSequenceRepository sequenceRepo,
                          TaskIdVoidRepository voidRepo,
                          TaskRepository taskRepo) {
        this.sequenceRepo = Objects.requireNonNull(sequenceRepo, "sequenceRepo");
        this.voidRepo = Objects.requireNonNull(voidRepo, "voidRepo");
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
    }

    /**
     * 自动取号。
     *
     * <p>序列到顶由序列端口翻译成 {@code E30102}（PG 的 {@code nextval} 越界报错不再落 500）。
     *
     * <p><b>序列落后识别（S-102）：</b>序列是「取号必走 DB 序列」，但库序列可能被回退/重建
     * （如从备份恢复、{@code setval} 回拨）而 {@code task} 表早已发到更大号。此时取出的号
     * 一定被占用，等到 {@code INSERT} 才撞 {@code uk_task_taskid_global} 就只剩一句
     * 「系统繁忙」且整笔事务回滚。这里在签发前查一次占用，撞上即抛
     * {@code E30107}（409，点名被占的号并提示对齐序列），不再静默 500。
     */
    public TaskId next(Long planId, Long operatorId) {
        long seq = sequenceRepo.nextValue();
        if (seq > MAX_SEQ) {
            throw new BusinessException(ErrorCode.E30102, String.valueOf(MAX_SEQ));
        }
        TaskId candidate = TaskId.ofSequence(seq);
        if (taskRepo.existsByTaskId(candidate.value())) {
            throw new BusinessException(ErrorCode.E30107, candidate.value());
        }
        return candidate;
    }

    /**
     * 手工指定编号。
     *
     * <p>手工指定意味着「在这个号之前的所有号永远不会被自动分配」，
     * 因此必须把这段空洞逐个登记作废，否则将来有人手工填到空洞里的号
     * 就会与已发出的号冲突而无人知情。
     *
     * <p>注意：登记空洞与返回编号必须在同一事务内，否则中途失败会留下
     * 「号被跳过但没登记」的记账缺口。
     */
    public TaskId assignManual(Long planId, Long operatorId, String manualTaskId) {
        TaskId candidate;
        try {
            candidate = TaskId.of(manualTaskId);
        } catch (BusinessException e) {
            throw new BusinessException(ErrorCode.E30101, String.valueOf(manualTaskId));
        }
        // 先串行化再查重：同一笔手工指定的「查占用/查作废/读序列/写作废」必须在同一把锁内，
        // 否则另一笔手工指定在此期间推移序列，本次就会把对方已发出的号写成 MANUAL_SKIP。
        sequenceRepo.lockAssign();
        if (taskRepo.existsByTaskId(candidate.value())) {
            throw new BusinessException(ErrorCode.E30103, candidate.value());
        }
        if (voidRepo.exists(candidate.value())) {
            throw new BusinessException(ErrorCode.E30105, candidate.value());
        }

        long target = candidate.asSequence();
        long current = sequenceRepo.currentValue();
        // 跨度上限：拒在写作废表之前，序列与作废表一行不动（被拒后仍可改小目标号重试）。
        if (target - current > MAX_MANUAL_SPAN) {
            throw new BusinessException(ErrorCode.E30106, String.valueOf(MAX_MANUAL_SPAN));
        }
        // 序列必须被推到 target，否则下一个自动号会撞上本次手工号；
        // 但 target 自身是本次要用的号，不能登记为作废——只作废严格小于 target 的空洞。
        while (current < target) {
            long gap = sequenceRepo.nextValue();
            if (gap < target) {
                voidRepo.insert(TaskId.ofSequence(gap).value(), planId, operatorId, "MANUAL_SKIP");
            }
            current = gap;
        }
        return candidate;
    }
}