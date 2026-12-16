package com.bank.cutplan.application.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryEditLockStore;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 编辑锁用例单测（T-S3-10，A-19 / A-20，设计 §8.3）。
 *
 * <p>验证的是「谁能拿到锁、谁被挡住、挡住时前端能拿到什么」，
 * 不验证 Redis 的原子性——那是 {@code RedisEditLockStoreIT} 的事。
 */
class EditLockServiceTest {

    private static final Long PLAN_ID = 100L;
    private static final Long TASK_PK = 1L;

    private InMemoryEditLockStore lockStore;
    private InMemoryTaskRepository taskRepo;
    private EditLockService service;

    @BeforeEach
    void setUp() {
        lockStore = new InMemoryEditLockStore();
        taskRepo = new InMemoryTaskRepository();
        taskRepo.save(Task.create(PLAN_ID, TaskId.of("000001"), "任务A",
            null, WbsCode.of("1"), 1));
        service = new EditLockService(lockStore, taskRepo);
    }

    @Test
    @DisplayName("A-19 首个用户拿到锁，返回 TTL 30s")
    void acquireSucceedsForFirstUser() {
        EditLockService.EditLockAcquired acquired = service.acquire(TASK_PK, "1001", "张三");

        assertThat(acquired.taskPk()).isEqualTo(TASK_PK);
        assertThat(acquired.ownerId()).isEqualTo("1001");
        assertThat(acquired.ttlSeconds()).isEqualTo(30L);
        assertThat(acquired.expiresAt()).isAfter(java.time.Instant.now());
    }

    @Test
    @DisplayName("R-03 对不存在的任务查锁状态抛 404：不能把「任务没了」当成「没人锁」")
    void assertTaskExistsRejectsMissingTask() {
        assertThatThrownBy(() -> service.assertTaskExists(999L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30222);
    }

    @Test
    @DisplayName("R-03 存在的任务查锁不抱错，没锁时 holder 为空")
    void assertTaskExistsPassesForExistingTask() {
        service.assertTaskExists(TASK_PK);
        assertThat(service.holder(TASK_PK)).isEmpty();
    }

    @Test
    @DisplayName("同一用户重复获取不报冲突：刷新页面不该把自己挡在外面")
    void reacquireBySameUserIsAllowed() {
        service.acquire(TASK_PK, "1001", "张三");

        EditLockService.EditLockAcquired again = service.acquire(TASK_PK, "1001", "张三");

        assertThat(again.ownerId()).isEqualTo("1001");
    }

    @Test
    @DisplayName("A-19 他人已持有：抛 E30221，data 带持有人姓名与剩余秒数")
    void acquireByOtherThrowsWithHolderInfo() {
        service.acquire(TASK_PK, "1001", "张三");

        assertThatThrownBy(() -> service.acquire(TASK_PK, "1002", "李四"))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                BusinessException ex = (BusinessException) e;
                assertThat(ex.code()).isEqualTo(ErrorCode.E30221);
                assertThat(ex.data())
                    .isInstanceOfSatisfying(EditLockService.EditLockConflict.class, data -> {
                        assertThat(data.holderName()).isEqualTo("张三");
                        assertThat(data.holderId()).isEqualTo("1001");
                        // 30s TTL 刚拿到，扣掉执行耗时后应是 29 或 30
                        assertThat(data.remainingSeconds()).isBetween(25L, 30L);
                    });
            });
    }

    @Test
    @DisplayName("A-20 只有持有者能释放，他人释放返回 false")
    void releaseOnlyByHolder() {
        service.acquire(TASK_PK, "1001", "张三");

        assertThat(service.release(TASK_PK, "1002")).isFalse();
        assertThat(service.holder(TASK_PK)).isPresent();
        assertThat(service.release(TASK_PK, "1001")).isTrue();
        assertThat(service.holder(TASK_PK)).isEmpty();
    }

    @Test
    @DisplayName("续期：持有人返回 true，他人返回 false")
    void renewOnlyByHolder() {
        service.acquire(TASK_PK, "1001", "张三");

        assertThat(service.renew(TASK_PK, "1002")).isFalse();
        assertThat(service.renew(TASK_PK, "1001")).isTrue();
    }

    @Test
    @DisplayName("写前检查：自己持锁放行，他人持锁抛 E30221")
    void assertNotLockedByOther() {
        service.acquire(TASK_PK, "1001", "张三");

        // 自己保存必须放行，否则用户永远存不了
        service.assertNotLockedByOther(TASK_PK, "1001");

        assertThatThrownBy(() -> service.assertNotLockedByOther(TASK_PK, "1002"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30221);
    }

    @Test
    @DisplayName("没有操作人时跳过锁检查：锁是体验优化，不能挡住无身份的内部调用")
    void assertSkipsWhenOperatorMissing() {
        service.acquire(TASK_PK, "1001", "张三");

        service.assertNotLockedByOther(TASK_PK, null);
        service.assertNotLockedByOther(TASK_PK, "  ");
    }

    @Test
    @DisplayName("锁过期后他人可以获取，不受残留值影响")
    void expiredLockCanBeAcquired() throws InterruptedException {
        lockStore.tryAcquire(TASK_PK, "1001", "张三", java.time.Duration.ofMillis(1));
        Thread.sleep(20);

        EditLockService.EditLockAcquired acquired = service.acquire(TASK_PK, "1002", "李四");

        assertThat(acquired.ownerId()).isEqualTo("1002");
    }

    @Test
    @DisplayName("任务不存在时获取锁报 E30222，而不是凭空建一把锁")
    void acquireOnMissingTaskThrows() {
        assertThatThrownBy(() -> service.acquire(999L, "1001", "张三"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30222);
    }

    @Test
    @DisplayName("没有身份不能获取锁（E10002）")
    void acquireWithoutOperatorThrows() {
        assertThatThrownBy(() -> service.acquire(TASK_PK, null, "张三"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10002);
    }
}
