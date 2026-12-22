package com.bank.cutplan.io.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import com.bank.cutplan.shared.ClockSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导出任务状态机（T-S4-03）。
 *
 * <p>盯住「非法流转要报错」：状态跳着走（比如没开始就成功）
 * 通常意味着两个 worker 同时处理了同一个任务。
 */
class ExportJobTest {

    private static final Instant NOW = Instant.parse("2026-12-14T02:00:00Z");

    @BeforeEach
    void setUp() {
        ClockSupport.install(Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    @DisplayName("新建任务：待渲染")
    void createIsPending() {
        ExportJob job = ExportJob.create(1024L, 7L, 1001L);

        assertThat(job.id()).isNull();
        assertThat(job.status()).isEqualTo(ExportStatus.PENDING);
        assertThat(job.planId()).isEqualTo(1024L);
        assertThat(job.templateId()).isEqualTo(7L);
    }

    @Test
    @DisplayName("开始渲染：PENDING → RENDERING")
    void startMovesToRendering() {
        ExportJob job = ExportJob.create(1024L, null, 1001L).start();

        assertThat(job.status()).isEqualTo(ExportStatus.RENDERING);
    }

    @Test
    @DisplayName("渲染完成：回写文件令牌与行数")
    void succeedStoresFileToken() {
        ExportJob job = ExportJob.create(1024L, null, 1001L).start().succeed("exports/1/a.xlsx", 42);

        assertThat(job.status()).isEqualTo(ExportStatus.SUCCEEDED);
        assertThat(job.fileToken()).isEqualTo("exports/1/a.xlsx");
        assertThat(job.totalRows()).isEqualTo(42);
        assertThat(job.state().finishedAt()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("渲染失败：记失败原因")
    void failStoresReason() {
        ExportJob job = ExportJob.create(1024L, null, 1001L).start().fail("模板缺列");

        assertThat(job.status()).isEqualTo(ExportStatus.FAILED);
        assertThat(job.errorMessage()).isEqualTo("模板缺列");
    }

    @Test
    @DisplayName("R-04 重试：失败的任务允许重新进入渲染中")
    void retryFromFailedAllowed() {
        ExportJob failed = ExportJob.create(1024L, null, 1001L).start().fail("模板缺列");

        ExportJob retried = failed.start();

        assertThat(retried.status()).isEqualTo(ExportStatus.RENDERING);
        assertThat(retried.errorMessage()).isNull();
    }

    @Test
    @DisplayName("R-06 已成功的任务不再开始，且 isSucceeded 可判")
    void succeededCannotRestart() {
        ExportJob done = ExportJob.create(1024L, null, 1001L).start().succeed("exports/1/a.xlsx", 1);

        assertThat(done.isSucceeded()).isTrue();
        assertThatThrownBy(done::start)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("状态不允许");
    }

    @Test
    @DisplayName("未完成的任务 isSucceeded 为假")
    void notSucceededWhileRendering() {
        ExportJob running = ExportJob.create(1024L, null, 1001L).start();

        assertThat(running.isSucceeded()).isFalse();
    }

    @Test
    @DisplayName("状态跳着走要报错（两个 worker 同时处理同一任务）")
    void illegalTransitionRejected() {
        ExportJob job = ExportJob.create(1024L, null, 1001L);

        assertThatThrownBy(() -> job.succeed("x", 1))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("状态不允许");
    }

    @Test
    @DisplayName("失败原因超长时截断（数据库列是 varchar(500)）")
    void longReasonTruncated() {
        ExportJob job = ExportJob.create(1024L, null, 1001L).start()
            .fail("x".repeat(800));

        assertThat(job.errorMessage()).hasSize(500);
    }

    @Test
    @DisplayName("失败原因为 null：照样落成 FAILED，错误信息保持 null（不能写成字符串 \"null\"）")
    void nullReasonKeptNull() {
        ExportJob job = ExportJob.create(1L, null, 1001L).start().fail(null);

        assertThat(job.status()).isEqualTo(ExportStatus.FAILED);
        // 写 "null" 会让前端显示乱码；保持 null 才能走「未知原因」的兜底文案
        assertThat(job.errorMessage()).isNull();
    }
}
