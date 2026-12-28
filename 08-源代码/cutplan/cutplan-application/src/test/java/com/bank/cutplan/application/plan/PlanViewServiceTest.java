package com.bank.cutplan.application.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.PlanView;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.plan.domain.repository.PlanViewRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

/**
 * 切片 S-30c2：我的视图服务（需求 4.17.4，Q30-1 方案 A：每人一份、仅本人可见）。
 *
 * <p>这里钉的是「单测看不见就变成越权或静默丢数据」的分支：
 * ownerId=0 被当成一个公共用户 → 匿名共享视图；同名覆盖时用未 trim 的名字去查 →
 * 插新行撞唯一索引 500；update 影响 0 行却报成功 → 用户以为存上了其实没存；
 * 读归档计划被一起拦掉 → 打开旧计划即报错。
 */
class PlanViewServiceTest {

    private static final long PLAN_ID = 721L;
    private static final long OWNER = 41L;
    private static final long OTHER = 42L;

    private FakeViews repo;

    @BeforeEach
    void setUp() {
        repo = new FakeViews();
    }

    private PlanViewService service(PlanStatus status) {
        return new PlanViewService(repo, planRepo(PLAN_ID, status));
    }

    private static PlanRepository planRepo(long planId, PlanStatus status) {
        Plan plan = Plan.create("P-VIEW", "我的视图测试计划", "B-2",
            TimeRange.of(Instant.now().minus(30, ChronoUnit.DAYS),
                Instant.now().plus(30, ChronoUnit.DAYS)), 1L);
        plan.restoreIdentity(planId, status, 1L);
        return id -> planId == id ? Optional.of(plan) : Optional.empty();
    }

    // ------------------------------------------------------------ 列表

    @Test
    @DisplayName("列表：只返回本人的视图，按名称排序，别人的同名视图不混进来")
    void listReturnsOnlyOwnViews() {
        repo.seed(PLAN_ID, OWNER, "B-视图", "{\"keyword\":\"b\"}");
        repo.seed(PLAN_ID, OWNER, "A-视图", "{\"keyword\":\"a\"}");
        repo.seed(PLAN_ID, OTHER, "A-视图", "{\"keyword\":\"别人的\"}");

        List<PlanViewView> views = service(PlanStatus.DRAFT).list(PLAN_ID, OWNER);

        assertThat(views).extracting(PlanViewView::name).containsExactly("A-视图", "B-视图");
        assertThat(views.get(0).criteria()).isEqualTo("{\"keyword\":\"a\"}");
        assertThat(views).allSatisfy(v -> assertThat(v.id()).isPositive());
    }

    @Test
    @DisplayName("列表：ownerId=0（未登录）→ E10002 且不查库（否则匿名共用一份视图）")
    void listRejectsAnonymous() {
        repo.seed(PLAN_ID, OWNER, "A-视图", "{\"keyword\":\"a\"}");

        assertThatThrownBy(() -> service(PlanStatus.DRAFT).list(PLAN_ID, 0L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E10002);
        assertThat(repo.listCalls).isZero();
    }

    @Test
    @DisplayName("列表：计划不存在 → E20002")
    void listRejectsMissingPlan() {
        assertThatThrownBy(() -> service(PlanStatus.DRAFT).list(999L, OWNER))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E20002);
    }

    @Test
    @DisplayName("列表：归档计划仍可读（归档只禁写，否则打开旧计划就报错）")
    void listStillWorksOnArchivedPlan() {
        repo.seed(PLAN_ID, OWNER, "A-视图", "{\"keyword\":\"a\"}");

        assertThat(service(PlanStatus.ARCHIVED).list(PLAN_ID, OWNER)).hasSize(1);
    }

    // ------------------------------------------------------------ 保存

    @Test
    @DisplayName("保存新视图：名字去空白后落库，返回库生成主键")
    void saveInsertsNewView() {
        PlanViewView saved = service(PlanStatus.DRAFT).save(PLAN_ID, OWNER, "  重点  ",
            "{\"keyword\":\"a\"}");

        assertThat(saved.id()).isPositive();
        assertThat(saved.name()).isEqualTo("重点");
        assertThat(saved.criteria()).isEqualTo("{\"keyword\":\"a\"}");
        assertThat(repo.insertCalls).isEqualTo(1);
        assertThat(repo.listByOwner(PLAN_ID, OWNER)).extracting(PlanView::name).containsExactly("重点");
    }

    @Test
    @DisplayName("同名覆盖：名字带空白也认作同名，改条件不插新行、主键不变")
    void saveSameNameOverwritesInPlace() {
        long existingId = repo.seed(PLAN_ID, OWNER, "重点", "{\"keyword\":\"old\"}");

        PlanViewView saved = service(PlanStatus.DRAFT).save(PLAN_ID, OWNER, " 重点 ",
            "{\"keyword\":\"new\"}");

        assertThat(saved.id()).isEqualTo(existingId);
        assertThat(saved.criteria()).isEqualTo("{\"keyword\":\"new\"}");
        assertThat(repo.insertCalls).isZero();
        assertThat(repo.listByOwner(PLAN_ID, OWNER)).hasSize(1);
        assertThat(repo.listByOwner(PLAN_ID, OWNER).get(0).criteria())
            .isEqualTo("{\"keyword\":\"new\"}");
    }

    @Test
    @DisplayName("同名覆盖：别人有同名视图不算「已有」——仍给本人新建一行")
    void saveDoesNotOverwriteOthersView() {
        long othersId = repo.seed(PLAN_ID, OTHER, "重点", "{\"keyword\":\"别人的\"}");

        PlanViewView saved = service(PlanStatus.DRAFT).save(PLAN_ID, OWNER, "重点",
            "{\"keyword\":\"我的\"}");

        assertThat(saved.id()).isNotEqualTo(othersId);
        assertThat(repo.listByOwner(PLAN_ID, OTHER).get(0).criteria())
            .isEqualTo("{\"keyword\":\"别人的\"}");
    }

    @Test
    @DisplayName("并发首次保存：insert 撞唯一索引后读回赢家改为覆盖，不报 500")
    void saveFallsBackToOverwriteOnConcurrentInsert() {
        long winnerId = repo.seed(PLAN_ID, OWNER, "重点", "{\"keyword\":\"win\"}");
        repo.raceOnInsert = true;

        PlanViewView saved = service(PlanStatus.DRAFT).save(PLAN_ID, OWNER, "重点",
            "{\"keyword\":\"mine\"}");

        assertThat(saved.id()).isEqualTo(winnerId);
        assertThat(repo.listByOwner(PLAN_ID, OWNER)).hasSize(1);
        assertThat(repo.listByOwner(PLAN_ID, OWNER).get(0).criteria())
            .isEqualTo("{\"keyword\":\"mine\"}");
    }

    @Test
    @DisplayName("并发首次保存：撞索引后赢家又没了 → E10001（不能静默成功）")
    void saveReportsConflictWhenWinnerVanished() {
        repo.duplicateThenMissing = true;

        assertThatThrownBy(() -> service(PlanStatus.DRAFT).save(PLAN_ID, OWNER, "重点",
            "{\"keyword\":\"mine\"}"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E10001);
        assertThat(repo.listByOwner(PLAN_ID, OWNER)).isEmpty();
    }

    @Test
    @DisplayName("同名覆盖：updateCriteria 影响 0 行（被并发删除）→ E10001，不报成功")
    void saveFailsWhenUpdateAffectsNoRow() {
        repo.seed(PLAN_ID, OWNER, "重点", "{\"keyword\":\"old\"}");
        repo.updateReturnsZero = true;

        assertThatThrownBy(() -> service(PlanStatus.DRAFT).save(PLAN_ID, OWNER, "重点",
            "{\"keyword\":\"new\"}"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E10001);
        assertThat(repo.listByOwner(PLAN_ID, OWNER).get(0).criteria())
            .isEqualTo("{\"keyword\":\"old\"}");
    }

    @Test
    @DisplayName("保存：空名 / 条件不是 JSON 对象 → E10001 且不落库")
    void saveRejectsInvalidNameAndCriteria() {
        PlanViewService svc = service(PlanStatus.DRAFT);

        assertThatThrownBy(() -> svc.save(PLAN_ID, OWNER, "  ", "{\"a\":1}"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E10001);
        assertThatThrownBy(() -> svc.save(PLAN_ID, OWNER, "重点", "[]"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E10001);
        assertThat(repo.insertCalls).isZero();
        assertThat(repo.listByOwner(PLAN_ID, OWNER)).isEmpty();
    }

    @Test
    @DisplayName("保存：归档计划 → E10001 且不落库；未登录（ownerId=0）→ E10002")
    void saveRejectsArchivedPlanAndAnonymous() {
        assertThatThrownBy(() -> service(PlanStatus.ARCHIVED).save(PLAN_ID, OWNER, "重点",
            "{\"a\":1}"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E10001);
        assertThatThrownBy(() -> service(PlanStatus.DRAFT).save(PLAN_ID, 0L, "重点",
            "{\"a\":1}"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E10002);
        assertThat(repo.insertCalls).isZero();
    }

    // ------------------------------------------------------------ 删除

    @Test
    @DisplayName("删除本人视图：软删成功；再删一次 → E10003（已不可见）")
    void deleteOwnViewThenSecondDeleteRejected() {
        long id = repo.seed(PLAN_ID, OWNER, "重点", "{\"a\":1}");
        PlanViewService svc = service(PlanStatus.DRAFT);

        svc.delete(PLAN_ID, id, OWNER);

        assertThat(repo.listByOwner(PLAN_ID, OWNER)).isEmpty();
        assertThatThrownBy(() -> svc.delete(PLAN_ID, id, OWNER))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E10003);
    }

    @Test
    @DisplayName("删别人的视图 / 不存在的视图 → E10003，且别人的行仍在")
    void deleteOthersViewRejected() {
        long othersId = repo.seed(PLAN_ID, OTHER, "重点", "{\"a\":1}");
        PlanViewService svc = service(PlanStatus.DRAFT);

        assertThatThrownBy(() -> svc.delete(PLAN_ID, othersId, OWNER))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E10003);
        assertThatThrownBy(() -> svc.delete(PLAN_ID, 987654L, OWNER))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E10003);
        assertThat(repo.listByOwner(PLAN_ID, OTHER)).hasSize(1);
    }

    @Test
    @DisplayName("删除：归档计划 → E10001；未登录 → E10002（都不碰库）")
    void deleteRejectsArchivedPlanAndAnonymous() {
        long id = repo.seed(PLAN_ID, OWNER, "重点", "{\"a\":1}");

        assertThatThrownBy(() -> service(PlanStatus.ARCHIVED).delete(PLAN_ID, id, OWNER))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E10001);
        assertThatThrownBy(() -> service(PlanStatus.DRAFT).delete(PLAN_ID, id, 0L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E10002);
        assertThat(repo.softDeleteCalls).isZero();
        assertThat(repo.listByOwner(PLAN_ID, OWNER)).hasSize(1);
    }

    // ------------------------------------------------------------ 假仓储

    /** 内存仓储：语义对齐 plan_view（同名唯一只算未删行、update/delete 都限定 ownerId）。 */
    private static final class FakeViews implements PlanViewRepository {

        private final Map<Long, PlanView> rows = new HashMap<>();
        private final Set<Long> deleted = new LinkedHashSet<>();
        private long seq = 100;
        private int listCalls;
        private int insertCalls;
        private int softDeleteCalls;
        private boolean updateReturnsZero;
        /** 模拟并发：第一次按名查不到，insert 撞唯一索引，之后能查到赢家。 */
        private boolean raceOnInsert;
        /** 模拟并发更极端：撞索引后赢家也查不到。 */
        private boolean duplicateThenMissing;

        long seed(long planId, long ownerId, String name, String criteria) {
            long id = ++seq;
            rows.put(id, PlanView.restore(id, planId, ownerId, name, criteria));
            return id;
        }

        @Override
        public List<PlanView> listByOwner(long planId, long ownerId) {
            listCalls++;
            return rows.values().stream()
                .filter(v -> !deleted.contains(v.id()))
                .filter(v -> v.planId() == planId && v.ownerId() == ownerId)
                .sorted((a, b) -> a.name().compareTo(b.name()))
                .toList();
        }

        @Override
        public Optional<PlanView> findByOwnerAndName(long planId, long ownerId, String name) {
            if (raceOnInsert && insertCalls == 0) {
                return Optional.empty();
            }
            if (duplicateThenMissing) {
                return Optional.empty();
            }
            return rows.values().stream()
                .filter(v -> !deleted.contains(v.id()))
                .filter(v -> v.planId() == planId && v.ownerId() == ownerId
                    && v.name().equals(name))
                .findFirst();
        }

        @Override
        public PlanView insert(PlanView view, long operatorId) {
            insertCalls++;
            if (raceOnInsert || duplicateThenMissing) {
                throw new DuplicateKeyException("uk_plan_view_owner_name");
            }
            boolean nameTaken = rows.values().stream()
                .filter(v -> !deleted.contains(v.id()))
                .anyMatch(v -> v.planId() == view.planId() && v.ownerId() == view.ownerId()
                    && v.name().equals(view.name()));
            if (nameTaken) {
                throw new DuplicateKeyException("uk_plan_view_owner_name");
            }
            long id = ++seq;
            PlanView saved = PlanView.restore(id, view.planId(), view.ownerId(), view.name(),
                view.criteria());
            rows.put(id, saved);
            return saved;
        }

        @Override
        public int updateCriteria(long id, long ownerId, String criteria, long operatorId) {
            if (updateReturnsZero) {
                return 0;
            }
            PlanView row = rows.get(id);
            if (row == null || deleted.contains(id) || row.ownerId() != ownerId) {
                return 0;
            }
            rows.put(id, row.withCriteria(criteria));
            return 1;
        }

        @Override
        public int softDelete(long id, long ownerId, long operatorId) {
            softDeleteCalls++;
            PlanView row = rows.get(id);
            if (row == null || deleted.contains(id) || row.ownerId() != ownerId) {
                return 0;
            }
            deleted.add(id);
            return 1;
        }
    }
}
