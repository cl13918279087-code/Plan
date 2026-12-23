package com.bank.cutplan.application.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.schedule.domain.model.Baseline;
import com.bank.cutplan.schedule.domain.repository.BaselineRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditAction;
import com.bank.cutplan.shared.audit.InMemoryAuditLogRepository;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 基线服务（T-S4-06）。
 *
 * <p>重点是「发布基线 = 自动撤销旧基线 + 插新基线 + 写审计」这三件事必须同时发生，
 * 而且旧基线撤销失败（别人抢先）时要整单失败，不能插出两条生效基线。
 *
 * <p>用内存替身而不是 Mock：同模块的其它用例（RescheduleServiceTest 等）也是这么写的，
 * 端口一多，Mock 的样板代码比替身还长。
 */
class BaselineServiceTest {

    private static final long PLAN_ID = 1024L;
    private static final long OPERATOR = 1001L;

    private FakeBaselineRepository baselineRepo;
    private InMemoryTaskRepository taskRepo;
    private InMemoryAuditLogRepository auditRepo;
    private BaselineService service;

    @BeforeEach
    void setUp() {
        baselineRepo = new FakeBaselineRepository();
        taskRepo = new InMemoryTaskRepository();
        auditRepo = new InMemoryAuditLogRepository();
        service = new BaselineService(baselineRepo, taskRepo, auditRepo,
            tasks -> "{\"tasks\":" + tasks.size() + "}");
    }

    @Test
    @DisplayName("首次发布：序号取下一个，写审计")
    void publishCreatesFirstBaseline() {
        taskRepo.save(task(1L, "任务A"));
        taskRepo.save(task(2L, "任务B"));

        BaselineService.BaselinePublished published = service.publish(PLAN_ID, OPERATOR, null);

        assertThat(published.baselineNo()).isEqualTo(1);
        assertThat(published.taskCount()).isEqualTo(2);
        assertThat(published.baselineId()).isNotNull();
        assertThat(published.revokedBaselineNo()).isNull();
        assertThat(auditRepo.countOf(AuditAction.BASELINE)).isEqualTo(1L);
        assertThat(auditRepo.entries().get(0).afterData()).containsEntry("baselineNo", 1);
    }

    @Test
    @DisplayName("再次发布：旧基线自动撤销，理由留痕")
    void publishRevokesPreviousActiveBaseline() {
        taskRepo.save(task(1L, "任务A"));
        service.publish(PLAN_ID, OPERATOR, null);

        BaselineService.BaselinePublished published = service.publish(PLAN_ID, OPERATOR, null);

        assertThat(published.revokedBaselineNo()).isEqualTo(1);
        assertThat(published.baselineNo()).isEqualTo(2);
        assertThat(baselineRepo.revokeReasons).hasSize(1);
        assertThat(baselineRepo.revokeReasons.get(0)).contains("自动撤销");
        assertThat(baselineRepo.findActive(PLAN_ID)).isPresent();
    }

    @Test
    @DisplayName("旧基线撤销失败（并发被别人撤销）：整单失败，不插新基线")
    void publishFailsWhenRevokeLostRace() {
        taskRepo.save(task(1L, "任务A"));
        service.publish(PLAN_ID, OPERATOR, null);
        baselineRepo.revokeResult = 0;

        assertThatThrownBy(() -> service.publish(PLAN_ID, OPERATOR, null))
            .isInstanceOf(BusinessException.class);

        assertThat(baselineRepo.inserted).hasSize(1);
        assertThat(auditRepo.countOf(AuditAction.BASELINE)).isEqualTo(1L);
    }

    @Test
    @DisplayName("空计划不能发布基线：没有任务的基线没有对比价值")
    void publishRejectedForEmptyPlan() {
        assertThatThrownBy(() -> service.publish(PLAN_ID, OPERATOR, null))
            .isInstanceOf(BusinessException.class);

        assertThat(baselineRepo.inserted).isEmpty();
    }

    @Test
    @DisplayName("撤销：写审计，记录撤销前后状态")
    void revokeWritesAudit() {
        taskRepo.save(task(1L, "任务A"));
        BaselineService.BaselinePublished published = service.publish(PLAN_ID, OPERATOR, null);

        service.revoke(PLAN_ID, published.baselineId(), OPERATOR, "需求变更");

        assertThat(baselineRepo.findActive(PLAN_ID)).isEmpty();
        assertThat(auditRepo.entries().get(1).beforeData()).containsEntry("status", "ACTIVE");
        assertThat(auditRepo.entries().get(1).afterData()).containsEntry("status", "REVOKED");
    }

    @Test
    @DisplayName("撤销不存在的基线报错")
    void revokeUnknownBaselineFails() {
        assertThatThrownBy(() -> service.revoke(PLAN_ID, 999L, OPERATOR, "需求变更"))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("手工撤销必须写理由：空理由由领域拒绝（撤销是管理动作，不能无声）")
    void revokeWithoutReasonRejected() {
        taskRepo.save(task(1L, "任务A"));
        BaselineService.BaselinePublished published = service.publish(PLAN_ID, OPERATOR, null);

        assertThatThrownBy(() -> service.revoke(PLAN_ID, published.baselineId(), OPERATOR, " "))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("理由");
        assertThat(baselineRepo.findActive(PLAN_ID)).isPresent();
    }

    @Test
    @DisplayName("发布时自动撤销旧基线：没给理由就用默认文案（这条路径不拦，是系统行为）")
    void publishWithBlankReasonUsesDefault() {
        taskRepo.save(task(1L, "任务A"));
        service.publish(PLAN_ID, OPERATOR, null);

        service.publish(PLAN_ID, OPERATOR, "   ");

        assertThat(baselineRepo.revokeReasons).isNotEmpty();
        assertThat(baselineRepo.revokeReasons.get(baselineRepo.revokeReasons.size() - 1))
            .isNotBlank();
    }

    @Test
    @DisplayName("撤销时基线已被别人撤掉（更新 0 行）：报 E30220 让前端刷新，不静默成功")
    void revokeLosesRace() {
        taskRepo.save(task(1L, "任务A"));
        BaselineService.BaselinePublished published = service.publish(PLAN_ID, OPERATOR, null);
        baselineRepo.revokeResult = 0;

        assertThatThrownBy(() -> service.revoke(PLAN_ID, published.baselineId(), OPERATOR, "重排"))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30220);
    }

    @Test
    @DisplayName("列表：不含快照正文，但摘要字段要齐（对比页靠 baselineId 再取原文）")
    void listReturnsSummaries() {
        taskRepo.save(task(1L, "任务A"));
        service.publish(PLAN_ID, OPERATOR, null);
        service.publish(PLAN_ID, OPERATOR, "第二版");

        List<BaselineService.BaselineSummary> summaries = service.list(PLAN_ID);

        assertThat(summaries).hasSize(2);
        // 按序号定位，不依赖仓储返回顺序
        BaselineService.BaselineSummary v2 = summaries.stream()
            .filter(x -> x.baselineNo() == 2).findFirst().orElseThrow();
        BaselineService.BaselineSummary v1 = summaries.stream()
            .filter(x -> x.baselineNo() == 1).findFirst().orElseThrow();
        assertThat(v2.taskCount()).isEqualTo(1);
        // 旧基线被自动撤销，撤销人就是发布人；新基线生效中
        assertThat(v1.status()).isEqualTo(Baseline.STATUS_REVOKED);
        assertThat(v1.revokedBy()).isEqualTo(OPERATOR);
        assertThat(v2.status()).isEqualTo(Baseline.STATUS_ACTIVE);
    }

    @Test
    @DisplayName("取快照原文：按 id 精确命中；不存在报 E30222 而不是返回 null")
    void snapshotById() {
        taskRepo.save(task(1L, "任务A"));
        BaselineService.BaselinePublished published = service.publish(PLAN_ID, OPERATOR, null);

        assertThat(service.snapshot(PLAN_ID, published.baselineId()).snapshot())
            .contains("tasks");

        assertThatThrownBy(() -> service.snapshot(PLAN_ID, 999L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30222);
    }

    private static Task task(long pk, String name) {
        Task task = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), name, null,
            WbsCode.root((int) pk), (int) pk);
        task.restoreIdentity(pk, 0);
        task.changeTime(TimeRange.of(Instant.parse("2026-12-14T00:00:00Z"),
                Instant.parse("2026-12-15T00:00:00Z")), ChangeCause.MANUAL, true);
        return task;
    }

    /** 基线仓储的内存替身：只实现服务用到的部分，并把撤销结果做成可控。 */
    private static final class FakeBaselineRepository implements BaselineRepository {

        private final List<Baseline> inserted = new ArrayList<>();
        private final List<String> revokeReasons = new ArrayList<>();
        private int revokeResult = 1;

        @Override
        public Optional<Baseline> findActive(long planId) {
            return inserted.stream().filter(Baseline::isActive).findFirst();
        }

        @Override
        public int nextBaselineNo(long planId) {
            return inserted.size() + 1;
        }

        @Override
        public Baseline insert(Baseline baseline) {
            Baseline saved = baseline.withId(100L + inserted.size());
            inserted.add(saved);
            return saved;
        }

        @Override
        public int revoke(long baselineId, long operatorId, Instant at, String reason) {
            revokeReasons.add(reason);
            if (revokeResult == 0) {
                return 0;
            }
            for (int i = 0; i < inserted.size(); i++) {
                Baseline candidate = inserted.get(i);
                if (candidate.id() != null && candidate.id() == baselineId) {
                    inserted.set(i, candidate.revoke(operatorId, at, reason));
                    return 1;
                }
            }
            return 0;
        }

        @Override
        public List<Baseline> listByPlan(long planId) {
            return List.copyOf(inserted);
        }
    }
}
