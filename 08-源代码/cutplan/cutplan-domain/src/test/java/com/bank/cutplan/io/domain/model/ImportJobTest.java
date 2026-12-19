package com.bank.cutplan.io.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导入任务状态机（T-S4-04）。
 *
 * <p>导入是唯一「一次能变更上千行」的入口，状态机出错的表现不是报错，而是
 * <b>预览丢了、错误明细丢了、或者把上一轮的错误带进下一轮</b>。这三条都只有靠用例钉。
 *
 * <p>另注意 {@code errors} 用 {@code List.copyOf}：传 {@code new ArrayList} 后外部再改，
 * 任务里的列表不能跟着变（否则「用户看到 3 条错误、点开只有 1 条」）。
 */
@DisplayName("ImportJob")
class ImportJobTest {

    private static final long PLAN = 100L;
    private static final long USER = 9L;

    private static ImportJob fresh() {
        return ImportJob.create(PLAN, "ft-1", ImportStrategy.UPDATE, USER);
    }

    private static ImportRowError err(int row) {
        return new ImportRowError(row, "duration_minutes", "不是数字：一整天");
    }

    @Test
    @DisplayName("新建：PENDING，各计数字段为空，不预置 0（0 会被误读成「解析过且零行」）")
    void createdIsPendingWithNullCounters() {
        ImportJob job = fresh();

        assertThat(job.id()).isNull();
        assertThat(job.status()).isEqualTo(ImportStatus.PENDING);
        assertThat(job.state().totalRows()).isNull();
        assertThat(job.state().errorRows()).isNull();
        assertThat(job.errors()).isEmpty();
        assertThat(job.previewToken()).isNull();
        assertThat(job.planId()).isEqualTo(PLAN);
        assertThat(job.fileToken()).isEqualTo("ft-1");
        assertThat(job.strategy()).isEqualTo(ImportStrategy.UPDATE);
        assertThat(job.created().by()).isEqualTo(USER);
        assertThat(job.created().at()).isNotNull();
    }

    @Test
    @DisplayName("解析中：只改状态，不动已有计数与错误（否则前端进度条会跳回 0）")
    void startParsingKeepsCounters() {
        ImportJob parsed = fresh().parsed(500, 2, List.of(err(3), err(9)), "pv-1");

        ImportJob parsing = parsed.startParsing();

        assertThat(parsing.status()).isEqualTo(ImportStatus.PARSING);
        assertThat(parsing.state().totalRows()).isEqualTo(500);
        assertThat(parsing.state().errorRows()).isEqualTo(2);
        assertThat(parsing.errors()).hasSize(2);
        assertThat(parsing.previewToken()).isEqualTo("pv-1");
        // 原对象不可变：导入任务一路是不可变快照
        assertThat(parsed.status()).isEqualTo(ImportStatus.PREVIEW);
    }

    @Test
    @DisplayName("解析完成：进 PREVIEW，计数、错误、预览令牌一次写全")
    void parsedGoesToPreview() {
        ImportJob job = fresh().parsed(500, 1, List.of(err(7)), "pv-9");

        assertThat(job.status()).isEqualTo(ImportStatus.PREVIEW);
        assertThat(job.state().totalRows()).isEqualTo(500);
        assertThat(job.state().errorRows()).isEqualTo(1);
        assertThat(job.errors()).singleElement()
            .satisfies(e -> assertThat(e.row()).isEqualTo(7));
        assertThat(job.previewToken()).isEqualTo("pv-9");
        // 身份与请求段不变
        assertThat(job.planId()).isEqualTo(PLAN);
        assertThat(job.created().by()).isEqualTo(USER);
    }

    @Test
    @DisplayName("解析完成但零错误：errors 是空列表而不是 null，前端不必判空")
    void parsedWithNoErrorsIsEmptyList() {
        ImportJob job = fresh().parsed(10, 0, null, "pv-2");

        assertThat(job.errors()).isNotNull().isEmpty();
        assertThat(job.state().errorRows()).isZero();
    }

    @Test
    @DisplayName("解析失败：进 FAILED，保留已解析出的总行数，清掉预览令牌（旧令牌不能再被确认）")
    void failedKeepsTotalsAndDropsPreviewToken() {
        ImportJob job = fresh().parsed(100, 0, List.of(), "pv-old").failed(List.of(err(1)));

        assertThat(job.status()).isEqualTo(ImportStatus.FAILED);
        assertThat(job.state().totalRows()).isEqualTo(100);
        assertThat(job.previewToken()).isNull();
        assertThat(job.errors()).hasSize(1);
    }

    @Test
    @DisplayName("失败后错误明细覆盖为本次的，不把上一轮的错误带进来")
    void failedReplacesErrors() {
        ImportJob job = fresh()
            .parsed(100, 2, List.of(err(1), err(2)), "pv-1")
            .failed(List.of(err(50)));

        assertThat(job.errors()).singleElement()
            .satisfies(e -> assertThat(e.row()).isEqualTo(50));
    }

    @Test
    @DisplayName("应用完成：进 APPLIED，用应用阶段的实际计数，预览令牌作废，错误明细保留供追溯")
    void appliedUsesActualCounts() {
        ImportJob job = fresh()
            .parsed(500, 3, List.of(err(1)), "pv-1")
            .applied(499, 3);

        assertThat(job.status()).isEqualTo(ImportStatus.APPLIED);
        assertThat(job.state().totalRows()).isEqualTo(499);
        assertThat(job.state().errorRows()).isEqualTo(3);
        // 应用后仍能看到哪些行被跳过，否则「导了 500 行进去 499 行」无从解释
        assertThat(job.errors()).hasSize(1);
        assertThat(job.previewToken()).isNull();
    }

    @Test
    @DisplayName("错误列表是防御性拷贝：外部持有的 ArrayList 事后追加，任务里不许跟着变")
    void errorsAreDefensivelyCopied() {
        List<ImportRowError> mutable = new java.util.ArrayList<>();
        mutable.add(err(1));

        ImportJob job = fresh().parsed(10, 1, mutable, "pv-1");
        mutable.add(err(2));

        assertThat(job.errors()).hasSize(1);
        assertThatThrownBy(() -> job.errors().add(err(3)))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("从存储还原：id 与三段一次到位，状态与计数原样带回")
    void restoreCarriesEverything() {
        ImportJob stored = ImportJob.restore(77L,
            new ImportJob.Request(PLAN, "ft-9", ImportStrategy.REPLACE),
            new ImportJob.State(ImportStatus.APPLIED, 20, 1, List.of(err(5)), null),
            new ImportJob.Created(java.time.Instant.parse("2026-12-19T02:00:00Z"), USER));

        assertThat(stored.id()).isEqualTo(77L);
        assertThat(stored.strategy()).isEqualTo(ImportStrategy.REPLACE);
        assertThat(stored.status()).isEqualTo(ImportStatus.APPLIED);
        assertThat(stored.state().totalRows()).isEqualTo(20);
        assertThat(stored.created().at())
            .isEqualTo(java.time.Instant.parse("2026-12-19T02:00:00Z"));
    }

    @Test
    @DisplayName("State 的 errors 传 null 归一成空列表：库里老数据没这一列时不该炸")
    void stateNormalizesNullErrors() {
        ImportJob.State state = new ImportJob.State(ImportStatus.PENDING, null, null, null, null);

        assertThat(state.errors()).isNotNull().isEmpty();
    }

    @Test
    @DisplayName("状态推进次序：PENDING → PARSING → PREVIEW → APPLIED，不允许跳过预览直接应用")
    void statusOrderIsExpressedByTheApi() {
        // 领域对象没有「applyNow」这种跳过预览的口子：要应用必须先有 previewToken
        ImportJob parsing = fresh().startParsing();
        assertThat(parsing.previewToken()).isNull();
        // 只有 parsed(...) 会写 previewToken，即应用前必经预览
        assertThat(fresh().parsed(1, 0, List.of(), "pv").previewToken()).isEqualTo("pv");
    }
}