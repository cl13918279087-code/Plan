package com.bank.cutplan.io.domain.model;

import com.bank.cutplan.shared.ClockSupport;
import java.time.Instant;

/**
 * 导出任务（T-S4-03）。
 *
 * <p>参数拆成三段（请求 / 状态 / 创建信息）有两个原因：
 * 一是 Checkstyle 的方法参数上限 7；二是这三段的变更频率完全不同——
 * 请求建好就不变，状态一路推进，创建信息从头到尾不动，
 * 混在一个对象里每次改状态都要重新构造全部字段。
 */
public record ExportJob(Long id, Request request, State state, Created created) {

    /**
     * 新建导出任务。
     *
     * @param planId     计划
     * @param templateId 使用的模板；null 表示用系统默认模板
     * @param createdBy  发起人
     */
    public static ExportJob create(long planId, Long templateId, long createdBy) {
        return new ExportJob(null, new Request(planId, templateId),
            new State(ExportStatus.PENDING, null, null, null, null),
            new Created(ClockSupport.instant(), createdBy));
    }

    /** 从存储还原。 */
    public static ExportJob restore(Long id, Request request, State state, Created created) {
        return new ExportJob(id, request, state, created);
    }

    /**
     * 开始渲染：PENDING → RENDERING；重试路径 FAILED → RENDERING。
     *
     * <p>为什么要放 FAILED 进来：渲染失败会抛回出箱，出箱按退避重试重新投递，
     * 而每次重投都会再走一遍这个方法。旧实现只允许 PENDING，于是第一次失败后
     * 每次重试都在状态机上抛 IllegalStateException——**表面上配了重试，实际
     * 一次都不会成功**，最后只剩一条 FAILED 和一份死信（R-04/R-06）。
     */
    public ExportJob start() {
        if (state.status() != ExportStatus.PENDING && state.status() != ExportStatus.FAILED) {
            throw new IllegalStateException(
                "导出任务状态不允许该操作：当前 " + state.status() + "，期望 PENDING 或 FAILED");
        }
        return withState(new State(ExportStatus.RENDERING, null, null, null, null));
    }

    /** 已经成功过了：重复投递的消息不该再渲染一遍。 */
    public boolean isSucceeded() {
        return state.status() == ExportStatus.SUCCEEDED;
    }

    /**
     * 渲染完成。
     *
     * @param fileToken 文件令牌
     * @param totalRows 导出行数
     */
    public ExportJob succeed(String fileToken, int totalRows) {
        requireStatus(ExportStatus.RENDERING);
        return withState(new State(ExportStatus.SUCCEEDED, fileToken, totalRows, null,
            ClockSupport.instant()));
    }

    /**
     * 渲染失败。
     *
     * @param message 失败原因
     */
    public ExportJob fail(String message) {
        requireStatus(ExportStatus.RENDERING);
        return withState(new State(ExportStatus.FAILED, null, null, truncate(message),
            ClockSupport.instant()));
    }

    private ExportJob withState(State newState) {
        return new ExportJob(id, request, newState, created);
    }

    private void requireStatus(ExportStatus expected) {
        if (state.status() != expected) {
            throw new IllegalStateException(
                "导出任务状态不允许该操作：当前 " + state.status() + "，期望 " + expected);
        }
    }

    /** 错误信息截断：数据库列是 varchar(500)，超长直接写不进去。 */
    private static String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() <= 500 ? message : message.substring(0, 500);
    }

    /** 计划 id。 */
    public long planId() {
        return request.planId();
    }

    /** 模板 id。 */
    public Long templateId() {
        return request.templateId();
    }

    /** 当前状态。 */
    public ExportStatus status() {
        return state.status();
    }

    /** 文件令牌。 */
    public String fileToken() {
        return state.fileToken();
    }

    /** 导出行数。 */
    public Integer totalRows() {
        return state.totalRows();
    }

    /** 失败原因。 */
    public String errorMessage() {
        return state.errorMessage();
    }

    /**
     * 导出请求。
     *
     * @param planId     计划
     * @param templateId 模板；null 表示系统默认模板
     */
    public record Request(long planId, Long templateId) {
    }

    /**
     * 任务状态。
     *
     * @param status       状态
     * @param fileToken    文件令牌
     * @param totalRows    导出行数
     * @param errorMessage 失败原因
     * @param finishedAt   结束时间
     */
    public record State(ExportStatus status, String fileToken, Integer totalRows,
                        String errorMessage, Instant finishedAt) {
    }

    /**
     * 创建信息。
     *
     * @param at 创建时间
     * @param by 发起人
     */
    public record Created(Instant at, long by) {
    }
}
