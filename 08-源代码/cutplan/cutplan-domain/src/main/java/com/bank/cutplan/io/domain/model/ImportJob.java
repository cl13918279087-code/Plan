package com.bank.cutplan.io.domain.model;

import com.bank.cutplan.shared.ClockSupport;
import java.time.Instant;
import java.util.List;

/**
 * 导入任务（T-S4-04）。
 *
 * <p>参数拆三段的原因与 {@link ExportJob} 一样：
 * 请求（导什么）不变、状态（解析到哪一步）一路推进、创建信息从头到尾不动。
 */
public record ImportJob(Long id, Request request, State state, Created created) {

    /**
     * 新建导入任务。
     *
     * @param planId    计划
     * @param fileToken 文件令牌
     * @param strategy  覆盖策略
     * @param createdBy 发起人
     */
    public static ImportJob create(long planId, String fileToken, ImportStrategy strategy,
                                   long createdBy) {
        return new ImportJob(null, new Request(planId, fileToken, strategy),
            new State(ImportStatus.PENDING, null, null, List.of(), null),
            new Created(ClockSupport.instant(), createdBy));
    }

    /** 从存储还原。 */
    public static ImportJob restore(Long id, Request request, State state, Created created) {
        return new ImportJob(id, request, state, created);
    }

    /** 开始解析。 */
    public ImportJob startParsing() {
        return withState(new State(ImportStatus.PARSING, state.totalRows(), state.errorRows(),
            state.errors(), state.previewToken()));
    }

    /**
     * 解析完成，生成差异预览待确认。
     *
     * @param totalRows   总行数
     * @param errorRows   出错行数
     * @param errors      行错误
     * @param previewToken 预览令牌
     */
    public ImportJob parsed(int totalRows, int errorRows, List<ImportRowError> errors,
                             String previewToken) {
        // 空错误明细由 State 统一归一成空列表：这里再 List.copyOf 会先对 null 抛 NPE，
        // 反而把 State 的兜底绕过去
        return withState(new State(ImportStatus.PREVIEW, totalRows, errorRows, errors,
            previewToken));
    }

    /** 解析失败。 */
    public ImportJob failed(List<ImportRowError> errors) {
        return withState(new State(ImportStatus.FAILED, state.totalRows(), state.errorRows(),
            errors, null));
    }

    /** 应用完成。 */
    public ImportJob applied(int totalRows, int errorRows) {
        return withState(new State(ImportStatus.APPLIED, totalRows, errorRows, state.errors(),
            null));
    }

    private ImportJob withState(State newState) {
        return new ImportJob(id, request, newState, created);
    }

    /** 计划 id。 */
    public long planId() {
        return request.planId();
    }

    /** 文件令牌。 */
    public String fileToken() {
        return request.fileToken();
    }

    /** 覆盖策略。 */
    public ImportStrategy strategy() {
        return request.strategy();
    }

    /** 当前状态。 */
    public ImportStatus status() {
        return state.status();
    }

    /** 行错误。 */
    public List<ImportRowError> errors() {
        return state.errors();
    }

    /** 预览令牌。 */
    public String previewToken() {
        return state.previewToken();
    }

    /**
     * 导入请求。
     *
     * @param planId    计划
     * @param fileToken 文件令牌
     * @param strategy  覆盖策略
     */
    public record Request(long planId, String fileToken, ImportStrategy strategy) {
    }

    /**
     * 任务状态。
     *
     * @param status       状态
     * @param totalRows    总行数
     * @param errorRows    出错行数
     * @param errors       行错误
     * @param previewToken 预览令牌
     */
    public record State(ImportStatus status, Integer totalRows, Integer errorRows,
                        List<ImportRowError> errors, String previewToken) {

        public State {
            errors = errors == null ? List.of() : List.copyOf(errors);
        }

        /** 错误明细（只读）。 */
        @Override
        public List<ImportRowError> errors() {
            return errors;
        }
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
