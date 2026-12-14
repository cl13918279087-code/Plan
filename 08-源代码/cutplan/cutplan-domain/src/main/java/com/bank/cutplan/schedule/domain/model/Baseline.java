package com.bank.cutplan.schedule.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * 计划基线（T-S4-06）。
 *
 * <p>基线的价值在于「定住一次承诺」：发布后用它和当前计划对比，看偏了多少。
 * 所以同一个计划**同时只能有一个 ACTIVE 基线**——两个活动基线比出来的偏差没有意义，
 * 谁也不知道该信哪个。这条约束由数据库唯一索引兜底，领域里也显式撤销旧基线，
 * 不做「先插再改」的隐式覆盖。
 *
 * <p>{@code snapshot} 存的是发布那一刻的任务快照（JSON 文本）。领域层不解析它：
 * 快照结构属于序列化细节，一旦领域对象认识 JSON 字段，改快照格式就得动领域模型。
 *
 * <p>字段多到超过 Checkstyle 的参数上限（7），所以拆成两个小记录：
 * {@link Data} 是「这条基线是什么」，{@link Revocation} 是「它什么时候被撤销的」。
 */
public class Baseline {

    /** 状态：生效中。 */
    public static final String STATUS_ACTIVE = "ACTIVE";
    /** 状态：已撤销。 */
    public static final String STATUS_REVOKED = "REVOKED";

    private final Long id;
    private final Data data;
    private final Revocation revocation;

    private Baseline(Long id, Data data, Revocation revocation) {
        this.id = id;
        this.data = data;
        this.revocation = revocation;
    }

    /** 新建一条待发布的基线（尚未落库，{@code id} 为空）。 */
    public static Baseline publish(long planId, int baselineNo, String snapshot, int taskCount,
                                   long publishedBy, Instant publishedAt) {
        if (snapshot == null || snapshot.isBlank()) {
            // 空快照的基线等于没发：对比时永远「零偏差」，比没有基线更误导人
            throw new IllegalArgumentException("基线快照不能为空");
        }
        if (taskCount <= 0) {
            throw new IllegalArgumentException("基线至少包含一个任务");
        }
        return new Baseline(null,
            new Data(planId, baselineNo, snapshot, taskCount, STATUS_ACTIVE, publishedBy,
                publishedAt),
            null);
    }

    /** 从库中还原（仓储专用）。 */
    public static Baseline restore(Long id, Data data, Revocation revocation) {
        return new Baseline(id, data, revocation);
    }

    /** 撤销：只能撤销生效中的基线，重复撤销是调用方的错，不是幂等操作。 */
    public Baseline revoke(long operatorId, Instant at, String reason) {
        if (!isActive()) {
            throw new IllegalStateException("只有生效中的基线可以撤销，当前状态：" + status());
        }
        if (reason == null || reason.isBlank()) {
            // 库里有 CHECK 约束要求理由非空：撤销基线是管理动作，必须留痕
            throw new IllegalArgumentException("撤销基线必须填写理由");
        }
        return new Baseline(id, data, new Revocation(operatorId, at, reason));
    }

    public boolean isActive() {
        return STATUS_ACTIVE.equals(status());
    }

    /** 带 id 的副本（仓储插入拿到自增主键后回填）。 */
    public Baseline withId(long newId) {
        return new Baseline(newId, data, revocation);
    }

    public Long id() {
        return id;
    }

    public long planId() {
        return data.planId();
    }

    public int baselineNo() {
        return data.baselineNo();
    }

    public String snapshot() {
        return data.snapshot();
    }

    public int taskCount() {
        return data.taskCount();
    }

    public String status() {
        // 状态是推导出来的：有撤销记录就是已撤销。
        // 不把 status 写回 data，是为了让「发布时的状态」保持原样可追溯，
        // 也不会出现 data 说 ACTIVE、revocation 说已撤销的分裂状态
        return revocation == null ? data.status() : STATUS_REVOKED;
    }

    public long publishedBy() {
        return data.publishedBy();
    }

    public Instant publishedAt() {
        return data.publishedAt();
    }

    public Long revokedBy() {
        return revocation == null ? null : revocation.operatorId();
    }

    public Instant revokedAt() {
        return revocation == null ? null : revocation.at();
    }

    public String revokeReason() {
        return revocation == null ? null : revocation.reason();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof Baseline baseline)) {
            return false;
        }
        return Objects.equals(id, baseline.id);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(id);
    }

    /**
     * 基线本体数据。
     *
     * @param planId      所属计划
     * @param baselineNo  计划内序号
     * @param snapshot    快照 JSON
     * @param taskCount   快照中的任务数
     * @param status      状态
     * @param publishedBy 发布人
     * @param publishedAt 发布时间
     */
    public record Data(long planId, int baselineNo, String snapshot, int taskCount, String status,
                       long publishedBy, Instant publishedAt) {
    }

    /**
     * 撤销信息。
     *
     * @param operatorId 撤销人
     * @param at         撤销时间
     * @param reason     撤销理由（非空）
     */
    public record Revocation(long operatorId, Instant at, String reason) {
    }
}
