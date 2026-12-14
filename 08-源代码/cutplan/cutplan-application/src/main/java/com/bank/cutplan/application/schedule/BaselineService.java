package com.bank.cutplan.application.schedule;

import com.bank.cutplan.schedule.domain.model.Baseline;
import com.bank.cutplan.schedule.domain.repository.BaselineRepository;
import com.bank.cutplan.schedule.domain.repository.BaselineSnapshotWriter;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditAction;
import com.bank.cutplan.shared.audit.AuditEntry;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.shared.ClockSupport;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * 基线发布与撤销（T-S4-06，设计 A-11 / §7.5）。
 *
 * <p>发布是「快照 + 唯一活动基线」两件事，必须同事务：先撤销旧基线再插新基线，
 * 中间失败会留下「没有活动基线」的空窗期（对比页会白屏），所以两步绑在一个事务里。
 *
 * <p>快照内容只存对比需要的字段，不存整条任务：基线是历史凭证，字段一多就会有人
 * 把它当「任务备份表」用，而备份与基线的保留策略完全不同（基线段不可变、备份可丢弃）。
 */
public class BaselineService {

    private final BaselineRepository baselineRepository;
    private final TaskRepository taskRepository;
    private final AuditLogRepository auditLogRepository;
    private final BaselineSnapshotWriter snapshotWriter;

    public BaselineService(BaselineRepository baselineRepository, TaskRepository taskRepository,
                           AuditLogRepository auditLogRepository,
                           BaselineSnapshotWriter snapshotWriter) {
        this.baselineRepository = baselineRepository;
        this.taskRepository = taskRepository;
        this.auditLogRepository = auditLogRepository;
        this.snapshotWriter = snapshotWriter;
    }

    /**
     * 发布基线。
     *
     * <p>自动撤销旧基线而不是报错拒绝：用户的意图明确是「以现在为准」，
     * 让他先手动撤销再发布只是多两次点击，却会让人以为系统坏了。
     * 但撤销必须留下理由，所以这里自动写一条「发布基线 B{n} 时自动撤销」。
     *
     * @param planId     计划
     * @param operatorId 操作人
     * @param reason     撤销旧基线时记录的理由；为空则用默认文案
     */
    @Transactional
    public BaselinePublished publish(long planId, long operatorId, String reason) {
        List<Task> tasks = taskRepository.findByPlan(planId);
        if (tasks.isEmpty()) {
            throw new BusinessException(ErrorCode.E30222, "计划下没有任务，无法发布基线");
        }
        Instant now = ClockSupport.instant();
        String snapshot = snapshotWriter.write(tasks);

        Optional<Baseline> active = baselineRepository.findActive(planId);
        active.ifPresent(old -> {
            String why = reason == null || reason.isBlank()
                ? "发布新基线时自动撤销"
                : reason;
            int rows = baselineRepository.revoke(old.id(), operatorId, now, why);
            if (rows == 0) {
                // 别人刚撤销过：说明并发发布了，让调用方重试拿新序号
                throw new BusinessException(ErrorCode.E30220, "基线已被他人撤销，请刷新后重试");
            }
        });

        int nextNo = baselineRepository.nextBaselineNo(planId);
        Baseline published = baselineRepository.insert(
            Baseline.publish(planId, nextNo, snapshot, tasks.size(), operatorId, now));

        auditLogRepository.write(new AuditEntry(planId, AuditAction.BASELINE, "BASELINE",
            String.valueOf(published.id()), null,
            Map.of("baselineNo", nextNo, "taskCount", tasks.size()),
            operatorId, AuditEntry.RESULT_SUCCESS));

        return new BaselinePublished(published.id(), nextNo, tasks.size(),
            active.map(Baseline::baselineNo).orElse(null));
    }

    /** 撤销基线。 */
    @Transactional
    public void revoke(long planId, long baselineId, long operatorId, String reason) {
        Baseline target = baselineRepository.listByPlan(planId).stream()
            .filter(baseline -> baseline.id() != null && baseline.id() == baselineId)
            .findFirst()
            .orElseThrow(() -> new BusinessException(ErrorCode.E30222, "基线不存在"));
        Baseline revoked = target.revoke(operatorId, ClockSupport.instant(), reason);
        int rows = baselineRepository.revoke(revoked.id(), operatorId, revoked.revokedAt(),
            revoked.revokeReason());
        if (rows == 0) {
            throw new BusinessException(ErrorCode.E30220, "基线已被他人撤销，请刷新后重试");
        }
        auditLogRepository.write(new AuditEntry(planId, AuditAction.BASELINE, "BASELINE",
            String.valueOf(baselineId), Map.of("status", Baseline.STATUS_ACTIVE),
            Map.of("status", Baseline.STATUS_REVOKED, "reason", reason == null ? "" : reason),
            operatorId, AuditEntry.RESULT_SUCCESS));
    }

    /** 列出基线（不含快照正文，列表页不需要几十 MB 的 JSON）。 */
    public List<BaselineSummary> list(long planId) {
        List<BaselineSummary> out = new ArrayList<>();
        for (Baseline baseline : baselineRepository.listByPlan(planId)) {
            out.add(new BaselineSummary(baseline.id(), baseline.baselineNo(), baseline.taskCount(),
                baseline.status(), baseline.publishedBy(), baseline.publishedAt(),
                baseline.revokedBy(), baseline.revokedAt(), baseline.revokeReason()));
        }
        return out;
    }

    /** 取快照原文（对比页用）。 */
    public Baseline snapshot(long planId, long baselineId) {
        return baselineRepository.listByPlan(planId).stream()
            .filter(baseline -> baseline.id() != null && baseline.id() == baselineId)
            .findFirst()
            .orElseThrow(() -> new BusinessException(ErrorCode.E30222, "基线不存在"));
    }

    /** 发布结果。 */
    public record BaselinePublished(Long baselineId, int baselineNo, int taskCount,
                                    Integer revokedBaselineNo) {
    }

    /** 列表用的基线摘要。 */
    public record BaselineSummary(Long baselineId, int baselineNo, int taskCount, String status,
                                  long publishedBy, Instant publishedAt, Long revokedBy,
                                  Instant revokedAt, String revokeReason) {
    }
}
