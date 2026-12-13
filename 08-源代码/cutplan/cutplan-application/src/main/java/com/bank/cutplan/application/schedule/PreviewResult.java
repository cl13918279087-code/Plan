package com.bank.cutplan.application.schedule;

import com.bank.cutplan.schedule.domain.model.PreviewItem;
import com.bank.cutplan.schedule.domain.model.ScheduleMetrics;
import com.bank.cutplan.schedule.domain.model.SchedulePreview;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.ScheduleConflict;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.ScheduleWarning;
import java.util.List;

/**
 * 重算预览的响应（A-10）。
 *
 * <p>字段与设计 §7.3 的 A-10 响应体一一对应：令牌、剩余有效期、摘要、明细、冲突。
 * 明细与冲突是给人看的，摘要给列表页顶部的一行提示用。
 *
 * <p>{@code metrics} 是本次重算的四段耗时（T-S2-12），随结果一起返回，
 * 联调与压测时不必去翻日志。
 */
public record PreviewResult(
    String previewToken,
    int expiresInSeconds,
    PreviewSummary summary,
    List<PreviewItem> items,
    List<ScheduleConflict> conflicts,
    List<ScheduleWarning> warnings,
    ScheduleMetrics metrics
) {

    public PreviewResult {
        items = List.copyOf(items);
        conflicts = List.copyOf(conflicts);
        warnings = List.copyOf(warnings);
    }

    /** 预览摘要。 */
    public record PreviewSummary(int changed, int conflicts, long totalDurationDeltaMinutes) {
    }
}
