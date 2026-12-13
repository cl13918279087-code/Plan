package com.bank.cutplan.application.schedule;

import com.bank.cutplan.schedule.domain.model.PreviewItem;
import com.bank.cutplan.task.domain.model.ChangeCause;
import java.time.Instant;
import java.util.List;

/**
 * 撤销预览的响应（A-12）。
 *
 * <p>用户点「撤销」后先看到这一屏（设计 §5.6.2）：谁改的、什么时候改的、
 * 改了什么、影响多少个任务、之后还有几次修订。确认之后才真正写回。
 *
 * <p>{@code interveningCount} 是「该步之后还有 N 次修订」：撤销的是整个计划的
 * 最近一步，不是「我自己的上一步」，所以别人的改动也会被一并影响，
 * 这个数字必须让用户看见。
 *
 * @param changeSetId      被撤销的变更集主键
 * @param previewToken     确认用的令牌（3 分钟有效）
 * @param expiresInSeconds 令牌剩余有效期
 * @param operatorId       这一步是谁做的
 * @param operatedAt       这一步的时间
 * @param cause            成因（手工 / 级联 / 约束 / 导入）
 * @param summary          变更摘要
 * @param items            字段级新旧值
 * @param affectedCount    涉及的任务数
 * @param interveningCount 该步之后还有多少次修订
 */
public record UndoPreview(
    Long changeSetId,
    String previewToken,
    int expiresInSeconds,
    long operatorId,
    Instant operatedAt,
    ChangeCause cause,
    String summary,
    List<PreviewItem> items,
    int affectedCount,
    int interveningCount
) {

    public UndoPreview {
        items = List.copyOf(items);
    }
}
