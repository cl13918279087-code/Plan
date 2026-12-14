package com.bank.cutplan.application.task;

import com.bank.cutplan.task.domain.model.Task;
import java.time.Instant;

/**
 * 版本冲突的上下文（T-S3-10，E30220）。
 *
 * <p>前端要弹三列对比弹窗（设计 §9.5）：「你的值 / 他的值 / 当前值」。
 * 「他的值」只能来自服务端——前端手里只有自己那份，猜不出别人改成了什么。
 * 所以服务端在抛 409 时必须把**当前快照**一并带回来，否则前端只能再查一次，
 * 既多一次往返，还可能查到比冲突发生更晚的版本（那时用户看到的就不是「谁改了什么」）。
 *
 * @param baseVersion    客户端提交时依据的版本
 * @param currentVersion 服务端当前版本
 * @param current        服务端当前快照（「他的值」）
 */
public record TaskConflictPayload(int baseVersion, int currentVersion, Snapshot current) {

    /**
     * 冲突涉及的字段快照。
     *
     * <p>只放**可编辑字段**：用户能改的就是这些，其余字段（编号、层级、状态）
     * 在冲突弹窗里没有可选项，列出来只是噪声。
     */
    public record Snapshot(
        Long taskPk,
        String taskId,
        String wbsCode,
        String name,
        Instant planStart,
        Instant planFinish,
        long durationMinutes,
        Long ownerId,
        Long stageId,
        Long systemId,
        boolean timeLocked,
        String status,
        int progress
    ) {
    }

    /** 由领域对象构造快照。 */
    public static TaskConflictPayload of(Task task, int baseVersion) {
        Instant start = task.planTime() == null ? null : task.planTime().start();
        Instant finish = task.planTime() == null ? null : task.planTime().finish();
        long minutes = task.duration() == null ? 0L : task.duration().minutes();
        return new TaskConflictPayload(baseVersion, task.version(), new Snapshot(
            task.id(),
            task.taskId() == null ? null : task.taskId().value(),
            task.wbsCode() == null ? null : task.wbsCode().value(),
            task.name(),
            start,
            finish,
            minutes,
            task.ownerId(),
            task.stageId(),
            task.systemId(),
            task.isTimeLocked(),
            task.status() == null ? null : task.status().name(),
            task.progress()));
    }
}
