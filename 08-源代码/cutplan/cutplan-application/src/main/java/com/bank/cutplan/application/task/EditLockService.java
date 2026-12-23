package com.bank.cutplan.application.task;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.repository.EditLockHolder;
import com.bank.cutplan.task.domain.repository.EditLockStore;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * 编辑锁用例（T-S3-10，A-19 / A-20，设计 §8.3）。
 *
 * <p>三类冲突在这里被明确区分开（设计 §9.5）：
 * <ul>
 *   <li>版本冲突 E30220：别人改过同一行 → 三列弹窗让用户选</li>
 *   <li>编辑锁冲突 E30221：别人正在编辑 → 行级提示，禁止进入编辑态</li>
 *   <li>预览过期 E30410：计划变了 → 轻提示并自动重算</li>
 * </ul>
 *
 * <p>编辑锁是**体验优化**，不是正确性保证：Redis 挂了、锁过期了，最多让两个人白干一次；
 * 真正防覆盖的是乐观锁。所以本服务在 Redis 不可用时必须照常放行，不能连带把编辑功能弄挂。
 */
public class EditLockService {

    /** 锁 TTL 30s：太短会在正常思考时被抢锁，太长会让崩溃后的锁空置（设计 §8.3）。 */
    public static final Duration DEFAULT_TTL = Duration.ofSeconds(30);

    private final EditLockStore store;
    private final TaskRepository taskRepo;

    public EditLockService(EditLockStore store, TaskRepository taskRepo) {
        this.store = Objects.requireNonNull(store, "store");
        this.taskRepo = Objects.requireNonNull(taskRepo, "taskRepo");
    }

    /**
     * A-19：获取编辑锁。
     *
     * <p>已被他人持有时抛 E30221，并把持有人与剩余秒数放进 data，
     * 前端据此渲染「张三正在编辑（还剩 24 秒）」的行级提示。
     */
    public EditLockAcquired acquire(Long taskPk, String operatorId, String operatorName) {
        if (operatorId == null || operatorId.isBlank()) {
            throw new BusinessException(ErrorCode.E10002);
        }
        if (taskRepo.findById(taskPk).isEmpty()) {
            throw new BusinessException(ErrorCode.E30222);
        }
        Optional<EditLockHolder> existing = store.holder(taskPk);
        if (existing.isPresent()) {
            if (isSelf(existing.get(), operatorId)) {
                // 自己已经拿着：当成续期。刷新页面、重开抽屉都会走到这里，
                // 不能因为"锁已存在"就把自己挡在外面
                return renewOrExplain(taskPk, operatorId, existing.get());
            }
            throw conflict(existing.get());
        }
        Optional<EditLockHolder> acquired =
            store.tryAcquire(taskPk, operatorId, operatorName, DEFAULT_TTL);
        if (acquired.isEmpty()) {
            // 检查与获取之间被抢走了：再查一次持有人，报同样的冲突
            Optional<EditLockHolder> now = store.holder(taskPk);
            if (now.isPresent() && !isSelf(now.get(), operatorId)) {
                throw conflict(now.get());
            }
            throw new BusinessException(ErrorCode.E30221, "其他用户")
                .withData(new EditLockConflict("其他用户", null, 0L));
        }
        EditLockHolder holder = acquired.get();
        return new EditLockAcquired(taskPk, operatorId, holder.expiresAt(),
            DEFAULT_TTL.toSeconds());
    }

    /** A-20：释放编辑锁。返回是否确实由该持有者释放。 */
    public boolean release(Long taskPk, String operatorId) {
        if (operatorId == null || operatorId.isBlank()) {
            return false;
        }
        return store.release(taskPk, operatorId);
    }

    /** 续期：前端每 10s 调一次。返回 false 表示锁已被别人拿走，前端应回滚未提交内容。 */
    public boolean renew(Long taskPk, String operatorId) {
        if (operatorId == null || operatorId.isBlank()) {
            return false;
        }
        return store.renew(taskPk, operatorId, DEFAULT_TTL);
    }

    /**
     * 任务不存在就抛 404（E30222）。
     *
     * <p>为什么状态查询也要校：不校的话，对已删任务的 pk 会返回 `locked=false`——
     * 前端看到的是「没人锁，可以改」，而真相是「这行已经没了」。两种语义在界面上
     * 长得一模一样，却会把用户引向一个不存在的任务（R-03）。
     */
    public void assertTaskExists(Long taskPk) {
        if (taskPk == null || taskRepo.findById(taskPk).isEmpty()) {
            throw new BusinessException(ErrorCode.E30222);
        }
    }

    /** 当前持有者；用于行级提示。 */
    public Optional<EditLockHolder> holder(Long taskPk) {
        return store.holder(taskPk);
    }

    /**
     * 写操作前的锁检查：别人正持有这把锁就别改。
     *
     * <p>注意这里只拦「别人正在编辑」的情况，不拦自己的锁——
     * 自己持有的锁在保存时必须能正常通过，否则用户永远保存不了。
     */
    public void assertNotLockedByOther(Long taskPk, String operatorId) {
        if (operatorId == null || operatorId.isBlank()) {
            return;
        }
        Optional<EditLockHolder> holder = store.holder(taskPk);
        if (holder.isPresent() && !isSelf(holder.get(), operatorId)) {
            throw conflict(holder.get());
        }
    }

    private static boolean isSelf(EditLockHolder holder, String operatorId) {
        return operatorId.equals(holder.ownerId());
    }

    /**
     * 续期，并在续期失败时如实回答（L-82）。
     *
     * <p>原实现直接丢弃 {@code renew} 的返回值、一律回「还剩 30 秒」。
     * 锁若在「读到 holder」与「续期」之间过期并被他人抢走，本端会拿着一个
     * 与事实相反的提示继续编辑：白改一轮，最后撞乐观锁 E30220 才发现。
     *
     * <p>现在的处理：续期失败就再查一次真实持有人——
     * <ul>
     *   <li>还是自己：说明只是 TTL 抖动（或另一实例刚帮我们续上），按成功返回；</li>
     *   <li>是别人：抛 E30221 并带上真实持有人，前端据此提示「编辑权已被 X 接管」；</li>
     *   <li>没人持有：锁过期后没人抢，重新走一次获取；拿不到再按冲突报。</li>
     * </ul>
     */
    private EditLockAcquired renewOrExplain(Long taskPk, String operatorId, EditLockHolder seen) {
        if (store.renew(taskPk, operatorId, DEFAULT_TTL)) {
            return new EditLockAcquired(taskPk, operatorId,
                Instant.now().plus(DEFAULT_TTL), DEFAULT_TTL.toSeconds());
        }
        Optional<EditLockHolder> now = store.holder(taskPk);
        if (now.isPresent()) {
            if (isSelf(now.get(), operatorId)) {
                return new EditLockAcquired(taskPk, operatorId, now.get().expiresAt(),
                    DEFAULT_TTL.toSeconds());
            }
            throw conflict(now.get());
        }
        Optional<EditLockHolder> reacquired =
            store.tryAcquire(taskPk, operatorId, seen.displayName(), DEFAULT_TTL);
        if (reacquired.isEmpty()) {
            Optional<EditLockHolder> raced = store.holder(taskPk);
            throw raced.map(EditLockService::conflict).orElseGet(() -> new BusinessException(
                ErrorCode.E30221, "其他用户")
                .withData(new EditLockConflict("其他用户", null, 0L)));
        }
        EditLockHolder holder = reacquired.get();
        return new EditLockAcquired(taskPk, operatorId, holder.expiresAt(),
            DEFAULT_TTL.toSeconds());
    }

    private static BusinessException conflict(EditLockHolder holder) {
        long remaining = Math.max(0L,
            Duration.between(Instant.now(), holder.expiresAt()).toSeconds());
        return new BusinessException(ErrorCode.E30221, holder.displayName())
            .withData(new EditLockConflict(holder.displayName(), holder.ownerId(), remaining));
    }

    /** 获取成功的结果。 */
    public record EditLockAcquired(Long taskPk, String ownerId, Instant expiresAt,
                                   long ttlSeconds) {
    }

    /** 冲突上下文：给前端渲染行级提示。 */
    public record EditLockConflict(String holderName, String holderId, long remainingSeconds) {
    }
}
