package com.bank.cutplan.schedule.domain.model;

import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 一次时间变更的完整记录（T-S2-08）。
 *
 * <p>变更集是「预览 → 应用 → 撤销」三件事的共同载体：
 * <ul>
 *   <li>预览阶段只算不落库，给前端看会改哪些任务、改成什么</li>
 *   <li>应用阶段落库并把本次变更的字段级明细存下来</li>
 *   <li>撤销阶段按明细反向写回，不依赖重算——重算会得到另一个结果</li>
 * </ul>
 *
 * <p>{@code itemCount} 落库冗余存一份，是为了列表页不必 JOIN 明细表就能显示
 * 「影响了多少项」。它由明细列表推导，不接受外部传入，避免两者对不上。
 */
public final class ChangeSet {

    /** 摘要最大长度，与 {@code sch_change_set.summary varchar(500)} 一致。 */
    private static final int SUMMARY_MAX = 500;

    private Meta meta;
    private final Long planId;
    private final ChangeCause cause;
    private final String summary;
    private final List<ChangeItem> items;

    private ChangeSet(Long planId, ChangeCause cause, String summary, List<ChangeItem> items,
                      Meta meta) {
        this.planId = Objects.requireNonNull(planId, "planId");
        this.cause = Objects.requireNonNull(cause, "cause");
        this.summary = summary;
        this.items = List.copyOf(items);
        this.meta = Objects.requireNonNull(meta, "meta");
    }

    /**
     * 记录一次变更。
     *
     * @param summary 摘要，空则按变更项自动生成
     */
    public static ChangeSet record(Long planId, ChangeCause cause, String summary,
                                   long operatorId, List<ChangeItem> items) {
        Objects.requireNonNull(items, "items");
        String text = (summary == null || summary.isBlank())
            ? summarize(cause, items) : summary.trim();
        if (text.length() > SUMMARY_MAX) {
            text = text.substring(0, SUMMARY_MAX);
        }
        return new ChangeSet(planId, cause, text, items, Meta.fresh(operatorId));
    }

    /**
     * 由一次正推结果生成变更集。
     *
     * <p>每个被推移的任务产出 plan_start / plan_finish 两项，工期变化时再加一项。
     * 任务在此前没有计划时间（{@code before == null}）时同样记录，撤销才能回到「没有时间」。
     *
     * @param afterVersions 任务 pk → 应用本次变更后的版本号；正推不改版本，由应用层 +1 传入
     */
    public static ChangeSet fromScheduleResult(Long planId, ChangeCause cause, long operatorId,
                                               ScheduleResult result,
                                               Map<Long, Integer> afterVersions) {
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(afterVersions, "afterVersions");
        List<ChangeItem> items = new ArrayList<>();
        for (ScheduleResult.TaskShift shift : result.changes()) {
            Integer version = afterVersions.get(shift.taskPk());
            if (version == null) {
                throw new IllegalArgumentException(
                    "任务 " + shift.taskPk() + " 缺少应用后的版本号，撤销将无法校验版本");
            }
            items.addAll(ChangeItem.ofShift(shift.taskPk(), shift.before(), shift.after(), version));
            Duration beforeDuration = shift.before() == null ? null
                : Duration.ofMinutes(shift.before().durationMinutes());
            Duration afterDuration = Duration.ofMinutes(shift.after().durationMinutes());
            if (beforeDuration == null || !beforeDuration.equals(afterDuration)) {
                items.add(ChangeItem.ofDuration(shift.taskPk(), beforeDuration, afterDuration, version));
            }
        }
        return record(planId, cause, null, operatorId, items);
    }

    /**
     * 生成撤销用的反向变更集。
     *
     * <p>版本号必须用「撤销后的新版本」而不是原值：撤销本身也是一次写入，
     * 版本继续往前走，否则后续再来一次撤销会撞上陈旧版本校验。
     *
     * @param currentVersions 任务 pk → 撤销后将写入的版本号
     */
    public static ChangeSet reversal(ChangeSet original, long operatorId,
                                     Map<Long, Integer> currentVersions) {
        Objects.requireNonNull(original, "original");
        Objects.requireNonNull(currentVersions, "currentVersions");
        List<ChangeItem> items = new ArrayList<>();
        for (ChangeItem item : original.items) {
            Integer version = currentVersions.get(item.taskPk());
            if (version == null) {
                throw new IllegalArgumentException("任务 " + item.taskPk() + " 缺少撤销后的版本号");
            }
            items.add(item.reversed(version));
        }
        String text = "撤销变更集 #" + original.id() + "：" + original.summary;
        return new ChangeSet(original.planId, ChangeCause.UNDO, trim(text), items,
            new Meta(null, original.id(), null, operatorId, Instant.now()));
    }

    /** 由任务当前快照反推变更项（用于手工编辑：old 与 new 都是已知的内存对象）。 */
    public static List<ChangeItem> diff(Long taskPk, TimeRange before, Task after, int afterVersion) {
        Objects.requireNonNull(after, "after");
        TimeRange now = after.planTime();
        List<ChangeItem> items = new ArrayList<>();
        if (now == null) {
            if (before != null) {
                items.add(ChangeItem.ofTime(taskPk, ChangeField.PLAN_START,
                    before.start(), before.start(), afterVersion));
            }
            return items;
        }
        items.addAll(ChangeItem.ofShift(taskPk, before, now, afterVersion));
        if (before == null || before.durationMinutes() != now.durationMinutes()) {
            items.add(ChangeItem.ofDuration(taskPk,
                before == null ? null : Duration.ofMinutes(before.durationMinutes()),
                Duration.ofMinutes(now.durationMinutes()), afterVersion));
        }
        return items;
    }

    /**
     * 由仓储重建（含主键与库中创建时间）。
     *
     * <p>与 {@link #record} 分开：重建是表达「库里已经是这样」，
     * 不重新生成摘要、不重置时间；合在一起会让读路径可能偷偷改写数据。
     */
    public static ChangeSet rebuild(Long planId, ChangeCause cause, String summary,
                                    List<ChangeItem> items, Meta meta) {
        return new ChangeSet(planId, cause, summary, items, meta);
    }

    /** 自动摘要：说清「改了几个任务、多少项」。 */
    private static String summarize(ChangeCause cause, List<ChangeItem> items) {
        long tasks = items.stream().map(ChangeItem::taskPk).distinct().count();
        return cause.name() + "：" + tasks + " 个任务、" + items.size() + " 项变更";
    }

    private static String trim(String text) {
        return text.length() > SUMMARY_MAX ? text.substring(0, SUMMARY_MAX) : text;
    }

    // ------------------------------------------------------------------
    // 状态变更
    // ------------------------------------------------------------------

    /** 被某个撤销变更集撤销。DDL 上 {@code undone_by} 唯一，一个变更只能被撤销一次。 */
    public void markUndoneBy(long undoChangeSetId) {
        if (meta.undoneBy() != null) {
            throw new IllegalStateException("变更集 #" + id() + " 已被 #" + meta.undoneBy() + " 撤销");
        }
        this.meta = new Meta(meta.id(), meta.reversedFrom(), undoChangeSetId,
            meta.operatorId(), meta.createdAt());
    }

    /** 由仓储回填主键与创建时间（数据库生成，不手填）。 */
    public void restoreIdentity(Long id, Instant createdAt) {
        this.meta = new Meta(id, meta.reversedFrom(), meta.undoneBy(), meta.operatorId(),
            createdAt == null ? meta.createdAt() : createdAt);
    }

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    public Long id() {
        return meta.id();
    }

    public Long planId() {
        return planId;
    }

    public ChangeCause cause() {
        return cause;
    }

    public String summary() {
        return summary;
    }

    /** 明细，按写入顺序（同一任务的开始、完成、工期相邻）。 */
    public List<ChangeItem> items() {
        return items;
    }

    public int itemCount() {
        return items.size();
    }

    public Long reversedFrom() {
        return meta.reversedFrom();
    }

    public Long undoneBy() {
        return meta.undoneBy();
    }

    public long operatorId() {
        return meta.operatorId();
    }

    public Instant createdAt() {
        return meta.createdAt();
    }

    public boolean isEmpty() {
        return items.isEmpty();
    }

    public boolean isUndone() {
        return meta.undoneBy() != null;
    }

    public boolean isUndo() {
        return cause == ChangeCause.UNDO;
    }

    /** 涉及的任务 pk，去重且保持首次出现顺序。 */
    public List<Long> affectedTaskPks() {
        Map<Long, Boolean> seen = new LinkedHashMap<>();
        for (ChangeItem item : items) {
            seen.putIfAbsent(item.taskPk(), Boolean.TRUE);
        }
        return List.copyOf(seen.keySet());
    }

    /** 按任务分组的明细，前端撤销预览按任务展示用。 */
    public Map<Long, List<ChangeItem>> itemsByTask() {
        Map<Long, List<ChangeItem>> grouped = new LinkedHashMap<>();
        for (ChangeItem item : items) {
            grouped.computeIfAbsent(item.taskPk(), k -> new ArrayList<>()).add(item);
        }
        return grouped;
    }

    /**
     * 持久化元信息。
     *
     * <p>聚成一个小对象而不是散落五个字段：构造函数与重建入口都会撞上参数上限，
     * 也便于整体替换（回填主键、标记撤销）。
     */
    public record Meta(Long id, Long reversedFrom, Long undoneBy, long operatorId,
                       Instant createdAt) {

        /** 尚未落库的新变更集。 */
        public static Meta fresh(long operatorId) {
            return new Meta(null, null, null, operatorId, Instant.now());
        }

        /** 从库中读回。 */
        public static Meta of(Long id, Long reversedFrom, Long undoneBy, long operatorId,
                              Instant createdAt) {
            return new Meta(id, reversedFrom, undoneBy, operatorId,
                createdAt == null ? Instant.now() : createdAt);
        }
    }
}
