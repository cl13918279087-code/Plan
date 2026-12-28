package com.bank.cutplan.application.plan;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.PlanView;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.plan.domain.repository.PlanViewRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

/**
 * 我的视图服务（需求 4.17.4，S-30c2；Q30-1 方案 A：每人一份、仅本人可见）。
 *
 * <p>三件事只有放在应用层才做得对：
 * <ol>
 *   <li><b>可见性边界</b>：{@code ownerId} 一律取调用人，不从请求体读——请求体里给
 *       {@code ownerId} 就等于允许替别人存视图。仓储的 update/delete 也都带
 *       {@code owner_id}，影响 0 行时这里给出 {@code E10003}，不静默当成功</li>
 *   <li><b>同名覆盖</b>：「保存」是 upsert：本人已有同名视图就改条件（主键不变，
 *       前端正在用的 {@code activeViewId} 不会失效），没有才新建。查重前先让领域对象
 *       把名字 trim 掉——用未 trim 的原始串去查，{@code " 视图 "} 会被当成新名字去插入，
 *       撞 {@code uk_plan_view_owner_name} 变 500</li>
 *   <li><b>并发首次保存</b>：同一人的两个标签页同时存同名视图，后到的那个 insert 会撞
 *       唯一索引。撞了不是报错，而是「读回赢家 → 覆盖它」，因为用户的意图就是覆盖保存</li>
 * </ol>
 *
 * <p>归档计划只禁写（保存/删除 E10001），<b>列表仍可读</b>：归档计划的成员仍需翻看自己
 * 存过的筛选条件；把读也拦掉会让前端「打开归档计划即报错」。
 */
public class PlanViewService {

    private final PlanViewRepository repository;
    private final PlanRepository planRepository;

    public PlanViewService(PlanViewRepository repository, PlanRepository planRepository) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.planRepository = Objects.requireNonNull(planRepository, "planRepository");
    }

    /** 本人在某计划下存过的全部视图（按名称稳定排序，归档计划也可读）。 */
    public List<PlanViewView> list(long planId, long ownerId) {
        requirePlan(planId);
        requireOwner(ownerId);
        return repository.listByOwner(planId, ownerId).stream().map(PlanViewView::of).toList();
    }

    /**
     * 保存（同名覆盖）。名字与条件由 {@link PlanView} 校验，非法一律 {@code E10001}。
     *
     * @param planId   计划主键
     * @param ownerId  调用人（视图归属人）
     * @param name     视图名称（前后空白会被去掉后比对同名）
     * @param criteria 条件快照，JSON 对象文本
     * @return 落库后的视图（覆盖时主键不变）
     */
    @Transactional(rollbackFor = Exception.class)
    public PlanViewView save(long planId, long ownerId, String name, String criteria) {
        requireWritable(requirePlan(planId));
        requireOwner(ownerId);
        PlanView draft = PlanView.create(planId, ownerId, name, criteria);
        Optional<PlanView> existing = repository.findByOwnerAndName(planId, ownerId, draft.name());
        if (existing.isPresent()) {
            return overwrite(existing.get(), draft.criteria(), ownerId);
        }
        try {
            return PlanViewView.of(repository.insert(draft, ownerId));
        } catch (DuplicateKeyException e) {
            // 并发首次保存同名视图：唯一索引只留一行，后到者改为覆盖赢家
            PlanView winner = repository.findByOwnerAndName(planId, ownerId, draft.name())
                .orElseThrow(() -> new BusinessException(ErrorCode.E10001,
                    "视图「" + draft.name() + "」保存冲突，请重试"));
            return overwrite(winner, draft.criteria(), ownerId);
        }
    }

    /**
     * 删除本人视图（软删）。
     *
     * <p>不存在、已删、或属于别人，仓储都只影响 0 行——三者对调用方是同一件事：
     * 「这条视图不是你的（或不在了）」，统一 {@code E10003}；不区分「不存在」是为了
     * 不泄露别人存了什么名字的视图。
     *
     * @param planId  计划主键
     * @param viewId  视图主键
     * @param ownerId 调用人
     */
    @Transactional(rollbackFor = Exception.class)
    public void delete(long planId, long viewId, long ownerId) {
        requireWritable(requirePlan(planId));
        requireOwner(ownerId);
        if (repository.softDelete(viewId, ownerId, ownerId) != 1) {
            throw new BusinessException(ErrorCode.E10003, "删除该视图");
        }
    }

    /** 覆盖条件并回传覆盖后的视图；影响 0 行说明条件已被删/被并发改动，不能报成功。 */
    private PlanViewView overwrite(PlanView existing, String criteria, long ownerId) {
        if (repository.updateCriteria(existing.id(), ownerId, criteria, ownerId) != 1) {
            throw new BusinessException(ErrorCode.E10001,
                "视图「" + existing.name() + "」已被删除或并发修改，请刷新后重试");
        }
        return PlanViewView.of(existing.withCriteria(criteria));
    }

    private Plan requirePlan(long planId) {
        return planRepository.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
    }

    /**
     * 归档计划的读操作放行、写操作拒绝。
     *
     * <p>与自定义字段（{@code CustomFieldService} 连列表都拦）刻意不同：视图是「查看」
     * 的辅助记忆，不是计划数据；归档后计划仍要能打开。
     */
    private static void requireWritable(Plan plan) {
        if (plan.status() == PlanStatus.ARCHIVED) {
            throw new BusinessException(ErrorCode.E10001, "计划已归档，不能修改我的视图");
        }
    }

    /**
     * 没有操作人 = 没登录（{@code E10002}），不是「没权限」。
     *
     * <p>不挡的话，{@code ownerId == 0} 会让所有匿名请求共用一份视图——别人存的条件
     * 你能看到、也能删。拦截器在 enforce 模式下已经拦了，这里是服务被直接调用时的兜底。
     */
    private static void requireOwner(long ownerId) {
        if (ownerId <= 0) {
            throw new BusinessException(ErrorCode.E10002);
        }
    }
}
