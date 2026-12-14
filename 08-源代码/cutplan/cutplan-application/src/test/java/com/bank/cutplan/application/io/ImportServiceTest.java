package com.bank.cutplan.application.io;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.io.domain.model.ImportParseResult;
import com.bank.cutplan.io.domain.model.ImportRow;
import com.bank.cutplan.io.domain.model.ImportRowError;
import com.bank.cutplan.io.domain.model.ImportStrategy;
import com.bank.cutplan.io.domain.repository.ImportFileReader;
import com.bank.cutplan.io.domain.repository.InMemoryImportJobRepository;
import com.bank.cutplan.io.domain.repository.ObjectStorage;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.repository.InMemoryPreviewStore;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导入解析（T-S4-04）。
 *
 * <p>盯住三件事：缺必填列整体拒绝、错行不中断、错误最多收 200 条。
 */
class ImportServiceTest {

    private static final long PLAN_ID = 1024L;

    private InMemoryImportJobRepository jobRepository;
    private InMemoryPreviewStore<ImportParseResult> previewStore;
    private FakeObjectStorage storage;
    private StubFileReader reader;

    @BeforeEach
    void setUp() {
        jobRepository = new InMemoryImportJobRepository();
        previewStore = new InMemoryPreviewStore<>();
        storage = new FakeObjectStorage();
        reader = new StubFileReader();
    }

    @Test
    @DisplayName("解析成功：表头归一后按列取值")
    void parsesRows() {
        reader.rows = List.of(
            List.of("编号", "名称", "计划开始", "工期(分钟)"),
            List.of("000001", "割接准备", "2026-12-14", 60),
            List.of("000002", "核心切换", "2026-12-15", 120));

        ImportParseResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, 1001L);

        assertThat(result.headerMap().get(0)).isEqualTo("task_id");
        assertThat(result.rows()).hasSize(2);
        assertThat(result.rows().get(0).values())
            .containsEntry("task_id", "000001")
            .containsEntry("name", "割接准备")
            .containsEntry("plan_start", "2026-12-14")
            .containsEntry("duration_minutes", "60");
        assertThat(result.errorRowCount()).isZero();
    }

    @Test
    @DisplayName("缺必填列整体拒绝，不逐行报错")
    void rejectsWhenRequiredColumnMissing() {
        reader.rows = List.of(
            List.of("名称", "工期"),
            List.of("割接准备", 60));

        assertThatThrownBy(() -> service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, 1001L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30601);
    }

    @Test
    @DisplayName("缺列时任务置失败，留得下失败痕迹")
    void marksJobFailedWhenColumnMissing() {
        reader.rows = List.of(List.of("名称"));

        assertThatThrownBy(() -> service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, 1001L))
            .isInstanceOf(BusinessException.class);

        assertThat(jobRepository.findById(1L).orElseThrow().status())
            .isEqualTo(com.bank.cutplan.io.domain.model.ImportStatus.FAILED);
    }

    @Test
    @DisplayName("错行不中断：类型转不过去的行记错误，其余行照常解析")
    void collectsRowErrorsWithoutStopping() {
        reader.rows = List.of(
            List.of("编号", "名称", "工期(分钟)"),
            List.of("000001", "割接准备", "60"),
            List.of("000002", "核心切换", "2.5 天"),
            List.of("000003", "业务验证", "30"));

        ImportParseResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, 1001L);

        assertThat(result.rows()).hasSize(3);
        assertThat(result.errorRowCount()).isEqualTo(1);
        assertThat(result.errors()).hasSize(1);
        ImportRowError error = result.errors().get(0);
        assertThat(error.row()).isEqualTo(3);
        assertThat(error.message()).contains("不是数字");
        assertThat(result.validRows()).hasSize(2);
    }

    @Test
    @DisplayName("错误行号按 Excel 里的行号报，不按读到的行号")
    void reportsExcelRowNumber() {
        reader.rows = List.of(
            List.of("2026 年度投产计划"),
            List.of("编号", "名称", "工期"),
            List.of("000001", "割接准备", "60"),
            List.of("000002", "核心切换", "2.5 天"));

        ImportParseResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, 1001L);

        assertThat(result.errorRowCount()).isEqualTo(1);
        assertThat(result.errors().get(0).row()).isEqualTo(4);
    }

    @Test
    @DisplayName("文件内编号重复算行错误")
    void detectsDuplicateTaskIdInFile() {
        reader.rows = List.of(
            List.of("编号", "名称"),
            List.of("000001", "割接准备"),
            List.of("000001", "重复行"));

        ImportParseResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, 1001L);

        assertThat(result.errorRowCount()).isEqualTo(1);
        assertThat(result.errors().get(0).message()).contains("重复");
    }

    @Test
    @DisplayName("错误最多收 200 条，超出部分标记截断")
    void capsErrorsAtTwoHundred() {
        List<List<Object>> rows = new ArrayList<>();
        rows.add(List.of("编号", "名称", "工期"));
        for (int i = 0; i < 250; i++) {
            rows.add(List.of(String.format("%06d", i + 1), "任务" + i, "2.5 天"));
        }
        reader.rows = rows;

        ImportParseResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, 1001L);

        assertThat(result.errors()).hasSize(ImportParseResult.MAX_ERRORS);
        assertThat(result.errorsCutOff()).isTrue();
        assertThat(result.errorRowCount()).isEqualTo(250);
    }

    @Test
    @DisplayName("表头不在第一行时能认出来")
    void findsHeaderRow() {
        reader.rows = List.of(
            List.of("2026 年度投产计划"),
            List.of("编号", "名称"),
            List.of("000001", "割接准备"));

        ImportParseResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, 1001L);

        assertThat(result.rows()).hasSize(1);
        assertThat(result.rows().get(0).values()).containsEntry("name", "割接准备");
    }

    @Test
    @DisplayName("计划不存在直接报错")
    void rejectsUnknownPlan() {
        ImportService service = new ImportService(jobRepository, reader, storage, previewStore,
            id -> Optional.empty());

        assertThatThrownBy(() -> service.uploadAndParse(9999L, "a.xlsx", "x".getBytes(),
            ImportStrategy.SKIP, 1001L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E20002);
    }

    @Test
    @DisplayName("覆盖策略必须显式给出")
    void requiresExplicitStrategy() {
        assertThatThrownBy(() -> service().uploadAndParse(PLAN_ID, "a.xlsx", "x".getBytes(),
            null, 1001L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30601);
    }

    @Test
    @DisplayName("解析结果按预览令牌存，5 分钟有效")
    void storesResultUnderPreviewToken() {
        reader.rows = List.of(
            List.of("编号", "名称"),
            List.of("000001", "割接准备"));

        ImportParseResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, 1001L);
        String token = jobRepository.findById(1L).orElseThrow().previewToken();

        assertThat(token).isNotBlank();
        assertThat(previewStore.size()).isEqualTo(1);
        assertThat(service().preview(PLAN_ID, token).rows()).hasSize(1);
        assertThat(result.rows()).hasSize(1);
    }

    @Test
    @DisplayName("预览令牌过期后取不到")
    void previewTokenExpires() {
        reader.rows = List.of(
            List.of("编号", "名称"),
            List.of("000001", "割接准备"));

        service().uploadAndParse(PLAN_ID, "a.xlsx", "x".getBytes(), ImportStrategy.SKIP, 1001L);
        String token = jobRepository.findById(1L).orElseThrow().previewToken();

        com.bank.cutplan.shared.ClockSupport.install(
            java.time.Clock.fixed(java.time.Instant.parse("2030-01-01T00:00:00Z"),
                java.time.ZoneOffset.UTC));

        assertThatThrownBy(() -> service().preview(PLAN_ID, token))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30410);
    }

    private ImportService service() {
        return new ImportService(jobRepository, reader, storage, previewStore, planRepository());
    }

    private static PlanRepository planRepository() {
        Plan plan = Plan.create("P001", "投产计划", "B1",
            com.bank.cutplan.task.domain.model.TimeRange.of(
                java.time.Instant.parse("2026-12-14T00:00:00Z"),
                java.time.Instant.parse("2026-12-15T00:00:00Z")), 1L);
        return id -> PLAN_ID == id ? Optional.of(plan) : Optional.empty();
    }

    /** 假的对象存储：只记键，不落盘。 */
    private static final class FakeObjectStorage implements ObjectStorage {

        private final Map<String, byte[]> content = new ConcurrentHashMap<>();

        @Override
        public String put(String key, byte[] bytes) {
            content.put(key, bytes);
            return key;
        }

        @Override
        public byte[] get(String key) {
            return content.getOrDefault(key, new byte[0]);
        }

        @Override
        public String downloadUrl(String fileToken) {
            return "local://" + fileToken;
        }
    }

    /** 假的文件读取器：直接给行。 */
    private static final class StubFileReader implements ImportFileReader {

        private List<List<Object>> rows = List.of();

        @Override
        public SheetData read(String fileToken) {
            return new SheetData(rows);
        }
    }
}
