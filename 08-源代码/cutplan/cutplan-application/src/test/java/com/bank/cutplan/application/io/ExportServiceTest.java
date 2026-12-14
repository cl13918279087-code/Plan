package com.bank.cutplan.application.io;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.io.domain.model.ExportJob;
import com.bank.cutplan.io.domain.model.ExportRequest;
import com.bank.cutplan.io.domain.model.ExportStatus;
import com.bank.cutplan.io.domain.repository.ExportJobRepository;
import com.bank.cutplan.io.domain.repository.InMemoryExportJobRepository;
import com.bank.cutplan.io.domain.repository.ObjectStorage;
import com.bank.cutplan.io.domain.repository.PlanExporter;
import com.bank.cutplan.messaging.domain.repository.InMemoryMessageTable;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 异步导出（T-S4-03）。
 *
 * <p>盯住「任务与消息同生共死」：建了任务就必须有消息，
 * 否则任务永远停在 PENDING 而没人知道。
 */
class ExportServiceTest {

    private InMemoryExportJobRepository jobRepository;
    private InMemoryMessageTable messageTable;
    private FakeExporter exporter;
    private FakeStorage storage;
    private ExportService service;

    @BeforeEach
    void setUp() {
        jobRepository = new InMemoryExportJobRepository();
        messageTable = new InMemoryMessageTable();
        exporter = new FakeExporter();
        storage = new FakeStorage();
        service = new ExportService(jobRepository, messageTable, event -> encode(event),
            exporter, storage);
    }

    @Test
    @DisplayName("发起导出：建任务并写一条出箱消息（同事务）")
    void startCreatesJobAndMessage() {
        ExportJob job = service.start(1024L, 7L, 1001L);

        assertThat(job.id()).isNotNull();
        assertThat(job.status()).isEqualTo(ExportStatus.PENDING);
        assertThat(messageTable.size()).isEqualTo(1);
        assertThat(messageTable.claimPending(java.time.Instant.now(), 10)).hasSize(1);
    }

    @Test
    @DisplayName("消息正文带上 jobId 与 planId，worker 靠它干活")
    void messageCarriesRequest() {
        ExportJob job = service.start(1024L, 7L, 1001L);

        var messages = messageTable.claimPending(java.time.Instant.now(), 10);
        assertThat(messages.get(0).payload()).contains(String.valueOf(job.id()))
            .contains("1024");
    }

    @Test
    @DisplayName("查进度：任务不存在报 E30609")
    void statusOfUnknownJobFails() {
        assertThatThrownBy(() -> service.status(999L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).code())
            .isEqualTo(ErrorCode.E30609);
    }

    @Test
    @DisplayName("渲染完成：回写文件令牌与行数")
    void completeStoresResult() {
        ExportJob job = service.start(1024L, null, 1001L);

        service.begin(job.id());
        service.complete(job.id(), "exports/1/a.xlsx", 42);

        ExportJob reloaded = service.status(job.id());
        assertThat(reloaded.status()).isEqualTo(ExportStatus.SUCCEEDED);
        assertThat(reloaded.fileToken()).isEqualTo("exports/1/a.xlsx");
        assertThat(reloaded.totalRows()).isEqualTo(42);
    }

    @Test
    @DisplayName("渲染失败：记失败原因")
    void failStoresReason() {
        ExportJob job = service.start(1024L, null, 1001L);

        service.begin(job.id());
        service.fail(job.id(), "模板缺列");

        ExportJob reloaded = service.status(job.id());
        assertThat(reloaded.status()).isEqualTo(ExportStatus.FAILED);
        assertThat(reloaded.errorMessage()).isEqualTo("模板缺列");
    }

    @Test
    @DisplayName("未完成时没有下载地址")
    void noDownloadUrlBeforeFinished() {
        ExportJob job = service.start(1024L, null, 1001L);

        assertThat(service.downloadUrl(job.id())).isNull();
    }

    @Test
    @DisplayName("完成后给出下载地址")
    void downloadUrlAfterFinished() {
        ExportJob job = service.start(1024L, null, 1001L);
        service.begin(job.id());
        service.complete(job.id(), "exports/1/a.xlsx", 1);

        assertThat(service.downloadUrl(job.id())).isEqualTo("local://exports/1/a.xlsx");
    }

    /** 固定格式的 JSON 编码：只求能被测试断言，不追求通用。 */
    private static String encode(Object event) {
        ExportRequest request = (ExportRequest) event;
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("jobId", request.jobId());
        map.put("planId", request.planId());
        map.put("templateId", request.templateId());
        StringBuilder sb = new StringBuilder("{");
        map.forEach((k, v) -> sb.append('"').append(k).append("\":")
            .append(v == null ? "null" : v).append(','));
        sb.setLength(sb.length() - 1);
        return sb.append('}').toString();
    }

    /** 假的导出器。 */
    private static final class FakeExporter implements PlanExporter {

        @Override
        public ExportResult export(long planId, Long templateId) {
            return new ExportResult("exports/" + planId + "/a.xlsx", 7);
        }
    }

    /** 假的对象存储。 */
    private static final class FakeStorage implements ObjectStorage {

        @Override
        public String put(String key, byte[] content) {
            return key;
        }

        @Override
        public byte[] get(String key) {
            return new byte[0];
        }

        @Override
        public String downloadUrl(String fileToken) {
            return "local://" + fileToken;
        }
    }
}
