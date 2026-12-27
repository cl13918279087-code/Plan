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
import com.bank.cutplan.plan.domain.PlanRole;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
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
    private FakeMembers members;
    private ExportService service;

    @BeforeEach
    void setUp() {
        jobRepository = new InMemoryExportJobRepository();
        messageTable = new InMemoryMessageTable();
        exporter = new FakeExporter();
        storage = new FakeStorage();
        members = new FakeMembers();
        service = new ExportService(jobRepository, messageTable, event -> encode(event),
            exporter, storage, members);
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

        assertThat(service.downloadUrl(job.id()))
            .isEqualTo("/api/v1/exports/" + job.id() + "/download");
    }

    @Test
    @DisplayName("鉴权下载：发起人本人可下")
    void downloadByOwnerSucceeds() {
        ExportJob job = service.start(1024L, null, 1001L);
        service.begin(job.id());
        service.complete(job.id(), "exports/1024/a.xlsx", 1);

        assertThat(service.downloadContent(job.id(), 1001L)).isEmpty();
    }

    @Test
    @DisplayName("鉴权下载：非成员即使知道 jobId 也拿不到（IDOR）")
    void downloadByStrangerDenied() {
        ExportJob job = service.start(1024L, null, 1001L);
        service.begin(job.id());
        service.complete(job.id(), "exports/1024/a.xlsx", 1);

        assertThatThrownBy(() -> service.downloadContent(job.id(), 2002L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
    }

    @Test
    @DisplayName("鉴权下载：匿名（无身份）一律拒绝")
    void downloadAnonymousDenied() {
        ExportJob job = service.start(1024L, null, 1001L);
        service.begin(job.id());
        service.complete(job.id(), "exports/1024/a.xlsx", 1);

        assertThatThrownBy(() -> service.downloadContent(job.id(), 0L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
    }

    @Test
    @DisplayName("查进度：他人的任务不能查（IDOR）")
    void statusOfOthersJobDenied() {
        ExportJob job = service.start(1024L, null, 1001L);

        assertThatThrownBy(() -> service.statusFor(job.id(), 2002L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
        assertThat(service.statusFor(job.id(), 1001L).id()).isEqualTo(job.id());
    }

    @Test
    @DisplayName("计划成员可查他人发起的导出")
    void statusByPlanMemberAllowed() {
        ExportJob job = service.start(1024L, null, 1001L);
        members.grant(1024L, 3003L, PlanRole.VIEWER);

        assertThat(service.statusFor(job.id(), 3003L).id()).isEqualTo(job.id());
    }

    @Test
    @DisplayName("R-04 失败后重试：第二次投递能把任务重新推到渲染中")
    void retryAfterFailureAllowed() {
        ExportJob job = service.start(1024L, null, 1001L);
        service.begin(job.id());
        service.fail(job.id(), "磁盘满");

        assertThat(service.begin(job.id())).isTrue();
        assertThat(service.status(job.id()).status()).isEqualTo(ExportStatus.RENDERING);
    }

    @Test
    @DisplayName("R-06 已成功的任务重复投递被跳过，不再渲染也不覆盖文件令牌")
    void duplicateDeliveryOfSucceededJobSkipped() {
        ExportJob job = service.start(1024L, null, 1001L);
        service.begin(job.id());
        service.complete(job.id(), "exports/1024/old.xlsx", 3);

        assertThat(service.begin(job.id())).isFalse();
        ExportJob reloaded = service.status(job.id());
        assertThat(reloaded.status()).isEqualTo(ExportStatus.SUCCEEDED);
        assertThat(reloaded.fileToken()).isEqualTo("exports/1024/old.xlsx");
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

    }

    /** 假的成员仓储：默认没有任何成员，测试里显式授权。 */
    private static final class FakeMembers implements PlanMemberRepository {

        private final Map<String, PlanRole> roles = new LinkedHashMap<>();

        void grant(long planId, long userId, PlanRole role) {
            roles.put(planId + ":" + userId, role);
        }

        @Override
        public java.util.Optional<PlanRole> findRole(long planId, long userId) {
            return java.util.Optional.ofNullable(roles.get(planId + ":" + userId));
        }

        @Override
        public java.util.List<com.bank.cutplan.plan.domain.PlanMember> listByPlan(
            long planId) {
            return java.util.List.of();
        }

        @Override
        public long insert(com.bank.cutplan.plan.domain.PlanMember member, long operatorId) {
            throw new UnsupportedOperationException("导出假仓储不写成员");
        }
    }
}
