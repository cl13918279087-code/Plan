package com.bank.cutplan.application.schedule;

import com.bank.cutplan.schedule.domain.model.Baseline;
import com.bank.cutplan.schedule.domain.model.BaselineDiff;
import com.bank.cutplan.schedule.domain.model.BaselineSnapshotRow;
import com.bank.cutplan.schedule.domain.repository.BaselineRepository;
import com.bank.cutplan.schedule.domain.repository.BaselineSnapshotReader;
import com.bank.cutplan.schedule.domain.service.BaselineDiffCalculator;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.util.List;

/**
 * 基线对比（需求 V2.0 · 4.18.1~4.18.2）。
 *
 * <p>只读：读基线快照 + 当前计划 + 依赖边，交给 {@link BaselineDiffCalculator} 算偏差，
 * 不写任何表、不写审计（对比是查询，不是管理动作）。
 *
 * <p><b>基线选择口径</b>：显式传 {@code baselineId} 就比那一条（含已撤销的历史基线——
 * 「相对上次评审偏了多少」正是要拿旧基线比）；不传就取当前生效基线。
 * 计划一条基线都没有时**报错 E30222**，不返回零偏差结果：
 * 「没有基线」与「零偏差」是两件事，混起来会让人以为计划没变。
 *
 * <p>已知缺口 L-87：全仓没有「基线不存在」专用错误码，E30222 的文案是
 * 「任务不存在或已删除」，自定义说明作为 args 被吞掉（前端只看到通用文案）。
 * 本方法沿用与 {@code BaselineService} 一致的 E30222，补码属二期整改。
 *
 * <p>多基线并存（Q23）尚未拍板：本服务已按「指定哪条比哪条」的接口形态实现，
 * 单条与多条语义都成立；是否放开多条并存只影响发布端，不影响这里。
 */
public class BaselineDiffService {

    private final BaselineRepository baselineRepository;
    private final BaselineSnapshotReader snapshotReader;
    private final TaskRepository taskRepository;
    private final DependencyRepository dependencyRepository;
    private final BaselineDiffCalculator calculator;

    public BaselineDiffService(BaselineRepository baselineRepository,
                               BaselineSnapshotReader snapshotReader,
                               TaskRepository taskRepository,
                               DependencyRepository dependencyRepository,
                               BaselineDiffCalculator calculator) {
        this.baselineRepository = baselineRepository;
        this.snapshotReader = snapshotReader;
        this.taskRepository = taskRepository;
        this.dependencyRepository = dependencyRepository;
        this.calculator = calculator;
    }

    /**
     * 对比基线（不传 {@code baselineId} 用当前生效基线）。
     *
     * @param planId     计划
     * @param baselineId 基线主键，可空
     */
    public BaselineDiff compare(long planId, Long baselineId) {
        Baseline baseline = resolve(planId, baselineId);
        List<BaselineSnapshotRow> rows = snapshotReader.read(baseline.snapshot());
        return calculator.calculate(baseline.id(), baseline.baselineNo(), rows,
            taskRepository.findByPlan(planId), dependencyRepository.findByPlan(planId));
    }

    private Baseline resolve(long planId, Long baselineId) {
        if (baselineId == null) {
            return baselineRepository.findActive(planId)
                .orElseThrow(() -> new BusinessException(ErrorCode.E30222,
                    "计划尚无生效基线，请先发布基线后再对比"));
        }
        return baselineRepository.listByPlan(planId).stream()
            .filter(baseline -> baseline.id() != null && baseline.id().equals(baselineId))
            .findFirst()
            .orElseThrow(() -> new BusinessException(ErrorCode.E30222, "基线不存在"));
    }
}
