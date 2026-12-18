package com.bank.cutplan.adapter.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.application.io.ExportService;
import com.bank.cutplan.io.domain.model.ExportRequest;
import com.bank.cutplan.io.domain.repository.PlanExporter;
import com.bank.cutplan.messaging.domain.MessagePayloadDecoder;
import com.bank.cutplan.messaging.domain.model.OutboxMessage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导出任务执行器（T-S4-03）。
 *
 * <p>不 Mock：用一个把四个状态推进方法都记下来的 {@link ExportService} 子类顶替，
 * 这样断言的是「worker 在什么情况下调了哪个方法、按什么顺序」——
 * 这正是重复投递作废、失败先落状态再抛出这两条规矩的全部内容。
 */
class ExportJobWorkerTest {

    private final RecordingExportService service = new RecordingExportService();
    private final FixedDecoder decoder = new FixedDecoder();
    private final ExportJobWorker worker = new ExportJobWorker(service, decoder);

    @Test
    @DisplayName("订阅的主题与导出服务一致")
    void topicMatchesExportService() {
        assertThat(worker.topic()).isEqualTo(ExportService.TOPIC);
    }

    @Test
    @DisplayName("正常投递：begin → render → complete，complete 带上文件令牌与行数")
    void rendersAndCompletes() {
        service.beginResult = true;
        service.renderResult = new PlanExporter.ExportResult("tok-1", 42);

        worker.handle(message(new ExportRequest(7L, 19L, 3L)));

        assertThat(service.calls).containsExactly("begin:7", "render:19:3", "complete:7:tok-1:42");
    }

    @Test
    @DisplayName("默认模板：templateId 为 null 时原样传给渲染器，不做替换")
    void passesNullTemplateThrough() {
        service.beginResult = true;
        service.renderResult = new PlanExporter.ExportResult("tok-2", 1);

        worker.handle(message(new ExportRequest(8L, 19L, null)));

        assertThat(service.calls).containsExactly("begin:8", "render:19:null", "complete:8:tok-2:1");
    }

    @Test
    @DisplayName("重复投递已成功的任务：直接作废，不渲染也不回写")
    void skipsAlreadySucceededJob() {
        service.beginResult = false;

        worker.handle(message(new ExportRequest(9L, 19L, null)));

        assertThat(service.calls).containsExactly("begin:9");
    }

    @Test
    @DisplayName("渲染失败：先落失败原因再抛出，且不写完成态")
    void recordsFailureThenRethrows() {
        service.beginResult = true;
        service.renderFailure = new IllegalStateException("磁盘写满");

        assertThatThrownBy(() -> worker.handle(message(new ExportRequest(10L, 19L, null))))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("磁盘写满");

        assertThat(service.calls).containsExactly("begin:10", "render:19:null", "fail:10:磁盘写满");
        assertThat(service.calls).noneMatch(c -> c.startsWith("complete:"));
    }

    @Test
    @DisplayName("出箱消息的正文被原样解成 ExportRequest")
    void decodesPayloadOfMessage() {
        service.beginResult = false;
        decoder.next = new ExportRequest(11L, 19L, null);
        ExportJobWorker w = new ExportJobWorker(service, decoder);

        w.handle(new OutboxMessage(1L, ExportService.TOPIC, "{\"jobId\":11}", 0, Instant.now()));

        assertThat(decoder.seenPayload).isEqualTo("{\"jobId\":11}");
        assertThat(decoder.seenType).isEqualTo(ExportRequest.class);
    }

    private OutboxMessage message(ExportRequest request) {
        decoder.next = request;
        return new OutboxMessage(1L, ExportService.TOPIC, "payload", 0, Instant.now());
    }

    /** 把消息正文解码固定成一条请求，同时记下收到的原文与目标类型。 */
    private static final class FixedDecoder implements MessagePayloadDecoder {

        private ExportRequest next;
        private String seenPayload;
        private Class<?> seenType;

        @Override
        public <T> T decode(String payload, Class<T> type) {
            seenPayload = payload;
            seenType = type;
            return type.cast(next);
        }
    }

    /** 只记录调用、不碰数据库：状态推进的正确性在 ExportServiceTest 里验。 */
    private static final class RecordingExportService extends ExportService {

        private final List<String> calls = new ArrayList<>();
        private boolean beginResult = true;
        private PlanExporter.ExportResult renderResult =
            new PlanExporter.ExportResult("tok", 0);
        private RuntimeException renderFailure;

        private RecordingExportService() {
            super(null, null, null, null, null, null);
        }

        @Override
        public boolean begin(long jobId) {
            calls.add("begin:" + jobId);
            return beginResult;
        }

        @Override
        public PlanExporter.ExportResult render(long planId, Long templateId) {
            calls.add("render:" + planId + ":" + templateId);
            if (renderFailure != null) {
                throw renderFailure;
            }
            return renderResult;
        }

        @Override
        public void complete(long jobId, String fileToken, int totalRows) {
            calls.add("complete:" + jobId + ":" + fileToken + ":" + totalRows);
        }

        @Override
        public void fail(long jobId, String message) {
            calls.add("fail:" + jobId + ":" + message);
        }
    }
}
