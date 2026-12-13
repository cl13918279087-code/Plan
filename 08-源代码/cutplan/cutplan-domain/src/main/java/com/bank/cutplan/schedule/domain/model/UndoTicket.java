package com.bank.cutplan.schedule.domain.model;

import com.bank.cutplan.task.domain.model.ChangeCause;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 一次撤销预览的凭据（T-S2-11）。
 *
 * <p>它是「预览 → 确认提交」之间服务端保存的那一份：用户看到的是
 * {@code UndoPreview}（含操作人、时间、摘要、后续变更数），而令牌里存的是
 * 真正要用来回退的数据——变更集主键、要写回的旧值、校验用的版本号。
 *
 * <p>为什么把 {@code items} 也存进来而不是提交时重读变更集：
 * 变更集本身是只追加的、不会被改写，重读也能拿到同样的内容；
 * 但把「用户当时看到的那一份」原样存下来，回退写回的就是用户确认过的东西，
 * 不受任何读路径差异影响。
 *
 * @param planId           计划主键
 * @param changeSetId      被撤销的变更集主键
 * @param items            要回退的字段级变更（新旧值互换后即为写回值）
 * @param baseVersions     各任务在原变更后的版本号，回退时的乐观锁依据
 * @param createdAt        预览生成时刻
 */
public record UndoTicket(
    Long planId,
    Long changeSetId,
    List<PreviewItem> items,
    Map<Long, Integer> baseVersions,
    Instant createdAt
) {

    public UndoTicket {
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(changeSetId, "changeSetId");
        items = List.copyOf(items);
        baseVersions = Map.copyOf(baseVersions);
        createdAt = createdAt == null ? Instant.now() : createdAt;
    }

    /** 涉及的任务主键，保持首次出现顺序。 */
    public List<Long> affectedTaskPks() {
        return items.stream().map(PreviewItem::taskPk).distinct().toList();
    }
}
