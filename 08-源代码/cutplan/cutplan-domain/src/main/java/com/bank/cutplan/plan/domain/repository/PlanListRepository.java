package com.bank.cutplan.plan.domain.repository;

import java.time.Instant;
import java.util.List;

/**
 * 计划列表读模型（展示用，D-13）。
 *
 * <p>为什么不放进 {@link PlanRepository}：那个端口是「按主键取整个聚合」，供排程与
 * 状态闸门用；列表是展示需求，两者混在一起会让领域端口的职责说不清。
 *
 * <p>为什么不写成 {@code findAll}：计划列表必须只返回**调用者参与的计划**。
 * 计划全表里有各分行、各批次的割接窗口，随手放开就是越权读；所以分页与成员过滤
 * 是这个端口的固有语义，不是调用方可选参数。
 */
public interface PlanListRepository {

    /**
     * 按成员身份分页取计划。
     *
     * @param userId 调用者，必须 &gt; 0
     * @param offset 起始偏移，&gt;= 0
     * @param limit  每页条数，&gt; 0
     */
    List<PlanSummary> findByMember(long userId, int offset, int limit);

    /** 该成员可见的计划总数（与 {@link #findByMember} 同口径）。 */
    long countByMember(long userId);

    /**
     * 一行计划摘要。
     *
     * <p>{@code role} 是「我在这个计划里的角色」，前端据此决定按钮是否可点；
     * 不含 remark、审计字段与删除标记——列表页不需要，外露只是多余信息。
     */
    record PlanSummary(Long id, String planCode, String planName, String batchNo,
                       Instant cutoverStart, Instant cutoverFinish,
                       String status, String role) {
    }
}
