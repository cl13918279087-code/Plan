package com.bank.cutplan.application.patrol;

import com.bank.cutplan.messaging.domain.repository.MessageTable;
import com.bank.cutplan.patrol.domain.model.PatrolFinding;
import com.bank.cutplan.patrol.domain.model.PatrolReport;
import com.bank.cutplan.patrol.domain.model.PlanTaskStructure;
import com.bank.cutplan.patrol.domain.repository.PatrolRepository;
import com.bank.cutplan.patrol.domain.service.WbsConsistencyChecker;
import com.bank.cutplan.shared.ClockSupport;
import com.bank.cutplan.task.domain.repository.TaskIdSequenceRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 日巡检（T-S4-08）：WBS 一致性、编号唯一性、出箱积压、编号余量。
 *
 * <p>四项检查的共同前提是「巡检自身绝不能因为数据坏了而挂掉」：结构与编号都在库里被
 * 人手工改过，正是需要巡检报出来的时刻，抛异常会让告警链路一起哑掉。所以每一项都只
 * 往发现项里加一条，不中断其余检查。
 */
public class PatrolService {

    private final PatrolRepository repository;
    private final MessageTable messageTable;
    private final TaskIdSequenceRepository sequenceRepository;
    private final WbsConsistencyChecker checker;
    private final PatrolSettings settings;

    public PatrolService(PatrolRepository repository, MessageTable messageTable,
                         TaskIdSequenceRepository sequenceRepository,
                         WbsConsistencyChecker checker, PatrolSettings settings) {
        this.repository = repository;
        this.messageTable = messageTable;
        this.sequenceRepository = sequenceRepository;
        this.checker = checker;
        this.settings = settings;
    }

    public PatrolReport inspect() {
        Instant now = ClockSupport.instant();
        List<PlanTaskStructure> structures = repository.loadAllStructures();
        Map<Long, List<PlanTaskStructure>> byPlan = new LinkedHashMap<>();
        for (PlanTaskStructure row : structures) {
            byPlan.computeIfAbsent(row.planId(), k -> new ArrayList<>()).add(row);
        }

        List<PatrolFinding> findings = new ArrayList<>();
        byPlan.forEach((planId, rows) -> findings.addAll(checker.check(planId, rows)));
        for (String taskId : repository.findDuplicatedTaskIds()) {
            findings.add(PatrolFinding.taskIdDuplicate(taskId));
        }
        appendOutboxFinding(findings, now);
        appendSequenceFinding(findings);
        return new PatrolReport(now, byPlan.size(), structures.size(), findings);
    }

    private void appendOutboxFinding(List<PatrolFinding> findings, Instant now) {
        long pending = messageTable.countPending(now);
        if (pending > settings.outboxBacklogLimit()) {
            findings.add(PatrolFinding.outboxBacklog(pending, settings.outboxBacklogLimit()));
        }
    }

    private void appendSequenceFinding(List<PatrolFinding> findings) {
        long current = sequenceRepository.currentValue();
        if (current >= settings.sequenceWarnValue()) {
            findings.add(PatrolFinding.sequenceExhaustion(current, settings.sequenceWarnValue()));
        }
    }
}