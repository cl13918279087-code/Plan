package com.bank.cutplan.application.io;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.io.domain.model.ImportDiff;
import com.bank.cutplan.io.domain.model.ImportJob;
import com.bank.cutplan.io.domain.model.ImportRowError;
import com.bank.cutplan.io.domain.model.ImportStatus;
import com.bank.cutplan.io.domain.model.ImportStrategy;
import com.bank.cutplan.io.domain.model.ImportValueConverter;
import com.bank.cutplan.io.domain.repository.ImportFileReader;
import com.bank.cutplan.io.domain.repository.InMemoryImportJobRepository;
import com.bank.cutplan.io.domain.repository.ObjectStorage;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanRole;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.repository.InMemoryChangeSetRepository;
import com.bank.cutplan.schedule.domain.repository.InMemoryPreviewStore;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.InMemoryAuditLogRepository;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskStatus;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryDependencyRepository;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import com.bank.cutplan.task.domain.repository.TaskIdSequenceRepository;
import com.bank.cutplan.task.domain.service.WbsOrchestrator;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导入：解析 + 差异 + 应用（T-S4-04 / T-S4-05）。
 *
 * <p>盯住四组规则：
 * <ul>
 *   <li>解析：缺必填列整体拒绝、错行不中断、错误最多 200 条；</li>
 *   <li>差异：SKIP 不覆盖、UPDATE 只写非空、REPLACE 以文件为准；</li>
 *   <li>应用：错行不许应用、版本冲突整批拒绝、父先建子后建；</li>
 *   <li>护栏：REPLACE 仅 OWNER、必须二次确认、先备份再改。
 * </ul>
 */
class ImportServiceTest {

    private static final long PLAN_ID = 1024L;
    private static final long OWNER_ID = 1001L;

    private InMemoryImportJobRepository jobs;
    private InMemoryPreviewStore<ImportDiff> diffStore;
    private InMemoryTaskRepository tasks;
    private InMemoryDependencyRepository deps;
    private InMemoryChangeSetRepository changeSets;
    private InMemoryAuditLogRepository audit;
    private FakeObjectStorage storage;
    private StubFileReader reader;
    private StubSequence sequence;
    private PlanRole role;

    @BeforeEach
    void setUp() {
        jobs = new InMemoryImportJobRepository();
        diffStore = new InMemoryPreviewStore<>();
        tasks = new InMemoryTaskRepository();
        deps = new InMemoryDependencyRepository();
        changeSets = new InMemoryChangeSetRepository();
        audit = new InMemoryAuditLogRepository();
        storage = new FakeObjectStorage();
        reader = new StubFileReader();
        sequence = new StubSequence();
        role = PlanRole.OWNER;
    }

    // ==================================================================
    // 解析
    // ==================================================================

    @Test
    @DisplayName("解析成功：表头归一后按列取值，新行进新增差异")
    void parsesRows() {
        reader.rows = List.of(
            List.of("编号", "名称", "计划开始", "工期(分钟)"),
            List.of("000001", "割接准备", "2026-12-14", 60),
            List.of("000002", "核心切换", "2026-12-15", 120));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.diff().creates()).hasSize(2);
        assertThat(result.diff().creates().get(0).changes())
            .containsEntry("task_id", "000001")
            .containsEntry("name", "割接准备")
            .containsEntry("plan_start", "2026-12-14")
            .containsEntry("duration_minutes", "60");
        assertThat(result.errorCount()).isZero();
    }

    @Test
    @DisplayName("表头在第 4 行也能识别：默认导出模板上面有 3 行标题（D-28 回归）")
    void locatesHeaderBelowTitleRows() {
        // 系统自己导出的文件长这样：3 行标题 + 第 4 行表头
        reader.rows = List.of(
            List.of("投产分时计划"),
            List.of("批次：2026-12-18 割接"),
            List.of("说明：导出时间 2026-12-17"),
            List.of("编号", "名称", "计划开始", "计划结束", "工期(分钟)"),
            List.of("000001", "割接准备", "2026-12-18 20:00", "2026-12-18 21:00", 60));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "export.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.errorCount()).isZero();
        assertThat(result.diff().creates()).hasSize(1);
        assertThat(result.diff().creates().get(0).changes())
            .containsEntry("plan_start", "2026-12-18T20:00")
            .containsEntry("plan_finish", "2026-12-18T21:00");
    }

    @Test
    @DisplayName("同一天的 20:00 → 21:00 不再误报「开始必须早于结束」（D-26 回归）")
    void acceptsSameDayWindowWithTime() {
        reader.rows = List.of(
            List.of("编号", "名称", "计划开始", "计划结束", "工期(分钟)"),
            List.of("000001", "割接准备", "2026-12-18 20:00", "2026-12-18 21:00", 60));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.errorCount()).isZero();
        assertThat(result.diff().errors()).isEmpty();
        assertThat(result.diff().creates()).hasSize(1);
    }

    @Test
    @DisplayName("缺必填列整体拒绝，不逐行报错")
    void rejectsWhenRequiredColumnMissing() {
        reader.rows = List.of(
            List.of("名称", "工期"),
            List.of("割接准备", 60));

        assertThatThrownBy(() -> service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30601);
    }

    @Test
    @DisplayName("缺列时任务置失败，留得下失败痕迹")
    void marksJobFailedWhenColumnMissing() {
        reader.rows = List.of(List.of("名称"));

        assertThatThrownBy(() -> service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID))
            .isInstanceOf(BusinessException.class);

        assertThat(jobs.findById(1L).orElseThrow().status())
            .isEqualTo(ImportStatus.FAILED);
    }

    @Test
    @DisplayName("文件打不开：业务码上抛，任务置 FAILED（不留在 PARSING 转圈）")
    void marksJobFailedWhenFileUnreadable() {
        reader.failure = new BusinessException(ErrorCode.E30613);

        assertThatThrownBy(() -> service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30613);

        assertThat(jobs.findById(1L).orElseThrow().status())
            .isEqualTo(ImportStatus.FAILED);
    }

    @Test
    @DisplayName("错行不中断：类型转不过去的行记错误，其余行照常解析")
    void collectsRowErrorsWithoutStopping() {
        reader.rows = List.of(
            List.of("编号", "名称", "工期(分钟)"),
            List.of("000001", "割接准备", "60"),
            List.of("000002", "核心切换", "2.5 天"),
            List.of("000003", "业务验证", "30"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.diff().creates()).hasSize(2);
        assertThat(result.errorCount()).isEqualTo(1);
        ImportRowError error = result.diff().errors().get(0);
        assertThat(error.row()).isEqualTo(3);
        assertThat(error.message()).contains("不是数字");
    }

    @Test
    @DisplayName("文件内编号重复算行错误")
    void detectsDuplicateTaskIdInFile() {
        reader.rows = List.of(
            List.of("编号", "名称"),
            List.of("000001", "割接准备"),
            List.of("000001", "重复行"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.errorCount()).isEqualTo(1);
        assertThat(result.diff().errors().get(0).message()).contains("重复");
    }

    @Test
    @DisplayName("编号不是 6 位数字在解析阶段就拦下")
    void rejectsNonSixDigitTaskId() {
        reader.rows = List.of(
            List.of("编号", "名称"),
            List.of("A00001", "割接准备"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.errorCount()).isEqualTo(1);
        assertThat(result.diff().errors().get(0).message()).contains("6 位数字");
    }

    @Test
    @DisplayName("错误最多收 200 条，超出部分只计数")
    void capsErrorsAtTwoHundred() {
        List<List<Object>> rows = new ArrayList<>();
        rows.add(List.of("编号", "名称", "工期"));
        for (int i = 0; i < 250; i++) {
            rows.add(List.of(String.format("%06d", i + 1), "任务" + i, "2.5 天"));
        }
        reader.rows = rows;

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.diff().errors()).hasSize(ImportParseResultLimits.MAX_ERRORS);
        assertThat(result.errorCount()).isEqualTo(250);
    }

    @Test
    @DisplayName("只有表头没有数据行：差异为空，不报错（用户常传一份空模板上来）")
    void headerOnlyFile() {
        reader.rows = List.of(List.of("编号", "名称", "工期"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "empty.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.errorCount()).isZero();
        assertThat(result.diff().creates()).isEmpty();
        assertThat(result.diff().updates()).isEmpty();
    }

    @Test
    @DisplayName("行里缺列（单元格少于表头）：缺的位置当空，不左移、不越界")
    void rowShorterThanHeader() {
        reader.rows = List.of(
            List.of("编号", "名称", "工期"),
            List.of("000001", "只有两格"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.errorCount()).isZero();
        assertThat(result.diff().creates()).hasSize(1);
        // 名称不能被「工期」那列的位置挤走；缺的工期是空值，不是「只有两格」
        java.util.Map<String, String> changes = result.diff().creates().get(0).changes();
        assertThat(changes.get("name")).isEqualTo("只有两格");
        assertThat(changes.get("duration_minutes")).isNull();
    }

    @Test
    @DisplayName("缺编号 / 缺名称：逐行报错并指出是哪列，不是笼统「格式错误」")
    void missingRequiredCells() {
        reader.rows = List.of(
            List.of("编号", "名称"),
            List.of("", "没有编号"),
            List.of("000002", ""));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.errorCount()).isEqualTo(2);
        assertThat(result.diff().errors()).extracting(ImportRowError::message)
            .anySatisfy(m -> assertThat(m).contains("task_id"))
            .anySatisfy(m -> assertThat(m).contains("name"));
        assertThat(result.diff().creates()).isEmpty();
    }

    @Test
    @DisplayName("父任务写成自己：当行报错，不能建出「自己是自己的父」")
    void selfParentRejected() {
        reader.rows = List.of(
            List.of("编号", "名称", "父任务编号"),
            List.of("000001", "自环", "000001"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.diff().creates()).isEmpty();
        assertThat(result.diff().errors()).extracting(ImportRowError::message)
            .anySatisfy(m -> assertThat(m).contains("父任务"));
    }

    @Test
    @DisplayName("父任务编号在文件和库里都不存在：报错并指出具体编号（不是「数据有问题」）")
    void unknownParentRejected() {
        reader.rows = List.of(
            List.of("编号", "名称", "父任务编号"),
            List.of("000001", "孤儿行", "000999"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.diff().creates()).isEmpty();
        assertThat(result.diff().errors()).extracting(ImportRowError::message)
            .anySatisfy(m -> assertThat(m).contains("000999"));
    }

    @Test
    @DisplayName("工期为负：报「不能为负数」，不允许写进去（负工期会让正推算出过去的日期）")
    void negativeDurationRejected() {
        reader.rows = List.of(
            List.of("编号", "名称", "工期"),
            List.of("000001", "负工期", -30));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.diff().creates()).isEmpty();
        assertThat(result.diff().errors()).extracting(ImportRowError::message)
            .anySatisfy(m -> assertThat(m).contains("负数"));
    }

    @Test
    @DisplayName("工期长过整个割接窗口：报错并给出窗口长度（否则这任务永远排不进去）")
    void durationBeyondCutoverWindowRejected() {
        // 测试里的计划窗口是 2026-12-14 → 2026-12-20，共 8640 分钟
        reader.rows = List.of(
            List.of("编号", "名称", "工期"),
            List.of("000001", "超长", 100_000));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.diff().creates()).isEmpty();
        assertThat(result.diff().errors()).extracting(ImportRowError::message)
            .anySatisfy(m -> assertThat(m).contains("割接窗口"));
    }

    @Test
    @DisplayName("开始晚于结束：报错，不当成「跨零点」放过")
    void reversedWindowRejected() {
        reader.rows = List.of(
            List.of("编号", "名称", "计划开始", "计划结束"),
            List.of("000001", "反了", "2026-12-15 10:00", "2026-12-15 09:00"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.diff().creates()).isEmpty();
        assertThat(result.diff().errors()).extracting(ImportRowError::message)
            .anySatisfy(m -> assertThat(m).contains("早于"));
    }

    @Test
    @DisplayName("时间落在割接窗口之外：报错（窗口外的任务排程器也排不出结果）")
    void windowOutsideCutoverRejected() {
        reader.rows = List.of(
            List.of("编号", "名称", "计划开始", "计划结束"),
            List.of("000001", "越界", "2026-12-25 08:00", "2026-12-25 09:00"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.diff().creates()).isEmpty();
        assertThat(result.diff().errors()).extracting(ImportRowError::message)
            .anySatisfy(m -> assertThat(m).contains("割接窗口"));
    }

    @Test
    @DisplayName("编号被别的计划占用：报错并指出编号（全系统唯一，不是本计划内唯一）")
    void taskIdOccupiedByOtherPlanRejected() {
        // 另一个计划（9999）先占了 000123
        Task otherPlan = Task.create(9999L, TaskId.of("000123"), "别人的任务", null,
            WbsCode.root(1), 1);
        tasks.save(otherPlan);

        reader.rows = List.of(
            List.of("编号", "名称"),
            List.of("000123", "我的任务"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.diff().creates()).isEmpty();
        assertThat(result.diff().errors()).extracting(ImportRowError::message)
            .anySatisfy(m -> assertThat(m).contains("000123").contains("其他计划"));
    }

    @Test
    @DisplayName("已完成任务不能靠导入改时间：批量动作没有逐条确认的余地，只能拒绝")
    void terminalTaskTimeChangeRejected() {
        Task done = saveExisting("000001", "已完成任务");
        // 先把时间定好再置为已完成：已完成状态本身就会拦「改时间需二次确认」
        done.changeTime(TimeRange.of(Instant.parse("2026-12-15T00:00:00Z"),
            Instant.parse("2026-12-15T01:00:00Z")),
            com.bank.cutplan.task.domain.model.ChangeCause.MANUAL, false);
        done.changeStatus(com.bank.cutplan.task.domain.model.TaskStatus.DONE, 100);
        tasks.save(done);

        reader.rows = List.of(
            List.of("编号", "名称", "计划开始", "计划结束"),
            List.of("000001", "已完成任务", "2026-12-16 08:00", "2026-12-16 09:00"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.UPDATE, OWNER_ID);

        assertThat(result.diff().updates()).isEmpty();
        assertThat(result.diff().errors()).extracting(ImportRowError::message)
            .anySatisfy(m -> assertThat(m).contains("已完成"));
    }

    @Test
    @DisplayName("UPDATE 应用：时间、工期、进度三类字段都落到任务上（不是只改名）")
    void appliesTimeDurationAndProgress() {
        Task existing = saveExisting("000001", "原名");
        existing.changeTime(TimeRange.of(Instant.parse("2026-12-15T00:00:00Z"),
            Instant.parse("2026-12-15T01:00:00Z")),
            com.bank.cutplan.task.domain.model.ChangeCause.MANUAL, false);
        existing.changeDuration(com.bank.cutplan.task.domain.model.Duration.ofMinutes(60), DurationUnit.MINUTE);
        tasks.save(existing);

        reader.rows = List.of(
            List.of("编号", "名称", "计划开始", "计划结束", "工期", "进度"),
            List.of("000001", "新名", "2026-12-16 08:00", "2026-12-16 10:00", 120, 50));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.UPDATE, OWNER_ID);
        service().apply(result.jobId(), result.previewToken(), OWNER_ID, false);

        Task after = tasks.findByTaskId("000001").orElseThrow();
        assertThat(after.name()).isEqualTo("新名");
        assertThat(after.planTime().start()).isEqualTo(Instant.parse("2026-12-16T00:00:00Z"));
        assertThat(after.duration().minutes()).isEqualTo(120);
        assertThat(after.progress()).isEqualTo(50);
        assertThat(after.status()).isEqualTo(com.bank.cutplan.task.domain.model.TaskStatus.IN_PROGRESS);
    }

    @Test
    @DisplayName("显式传错令牌：即便任务上有正确令牌也拒绝（不能靠「任务自带令牌」兜住误传）")
    void explicitWrongTokenRejected() {
        reader.rows = List.of(
            List.of("编号", "名称"),
            List.of("000001", "任务"));
        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThatThrownBy(() -> service().apply(result.jobId(), "wrong-token",
            OWNER_ID, false))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30410);
    }

    @Test
    @DisplayName("计划不存在直接报错")
    void rejectsUnknownPlan() {
        ImportService service = service();

        assertThatThrownBy(() -> service.uploadAndParse(9999L, "a.xlsx", "x".getBytes(),
            ImportStrategy.SKIP, OWNER_ID))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E20002);
    }

    @Test
    @DisplayName("覆盖策略必须显式给出")
    void requiresExplicitStrategy() {
        assertThatThrownBy(() -> service().uploadAndParse(PLAN_ID, "a.xlsx", "x".getBytes(),
            null, OWNER_ID))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30601);
    }

    // ==================================================================
    // 差异：三策略
    // ==================================================================

    @Test
    @DisplayName("SKIP：已有编号一律跳过，只插入新行")
    void skipOnlyInsertsNewRows() {
        saveExisting("000001", "库里原名");
        reader.rows = List.of(
            List.of("编号", "名称"),
            List.of("000001", "文件新名"),
            List.of("000002", "新增任务"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.diff().creates()).extracting(ImportDiff.DiffItem::taskId)
            .containsExactly("000002");
        assertThat(result.diff().ignores()).extracting(ImportDiff.DiffItem::taskId)
            .containsExactly("000001");
        assertThat(result.diff().updates()).isEmpty();

        ImportApplyResult applied = service().apply(result.jobId(), result.previewToken(),
            OWNER_ID, false);
        assertThat(applied.created()).isEqualTo(1);
        assertThat(tasks.findByTaskId("000001").orElseThrow().name()).isEqualTo("库里原名");
    }

    @Test
    @DisplayName("UPDATE：写非空字段，空单元格不覆盖库里的值")
    void updateWritesNonNullFieldsOnly() {
        Task existing = saveExisting("000001", "库里原名");
        reader.rows = List.of(
            List.of("编号", "名称", "工期(分钟)"),
            List.of("000001", "文件新名", ""));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.UPDATE, OWNER_ID);

        assertThat(result.diff().updates()).hasSize(1);
        assertThat(result.diff().updates().get(0).changes())
            .containsOnlyKeys("name");

        service().apply(result.jobId(), result.previewToken(), OWNER_ID, false);
        Task updated = tasks.findById(existing.id()).orElseThrow();
        assertThat(updated.name()).isEqualTo("文件新名");
    }

    @Test
    @DisplayName("REPLACE 软删同时清理依赖边：孤儿边不能留下来卡住人工改期（S-109）")
    void replaceSoftDeleteCleansDependencies() {
        Task stale = saveExisting("000001", "库里待删");
        Task kept = saveExisting("000002", "库里保留");
        deps.save(Dependency.create(PLAN_ID, stale.id(), kept.id(), DepType.FS, 0));
        reader.rows = List.of(
            List.of("编号", "名称"),
            List.of("000002", "库里保留"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.REPLACE, OWNER_ID);
        service().apply(result.jobId(), result.previewToken(), OWNER_ID, true);

        assertThat(tasks.findById(stale.id()).orElseThrow().isDeleted()).isTrue();
        assertThat(deps.findByPlan(PLAN_ID)).as("删掉的任务不能再在依赖表里留边")
            .isEmpty();
    }

    @Test
    @DisplayName("REPLACE 保留的子任务其父不在文件里：行上报错拦下，父与子一条不删（S-110）")
    void replaceRejectsKeptChildWhoseParentWillBeDeleted() {
        Task parent = saveExisting("000001", "父任务");
        Task child = saveChildExisting(parent, "000002", "子任务");
        reader.rows = List.of(
            List.of("编号", "名称", "父任务编号"),
            List.of("000002", "子任务", "000001"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.REPLACE, OWNER_ID);

        assertThat(result.diff().errors()).extracting(ImportRowError::message)
            .anySatisfy(m -> assertThat(m).contains("000001").contains("替换导入会删除它"));
        assertThatThrownBy(() -> service().apply(result.jobId(), result.previewToken(),
            OWNER_ID, true))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30612);
        assertThat(tasks.findById(parent.id()).orElseThrow().isDeleted()).isFalse();
        assertThat(tasks.findById(child.id()).orElseThrow().isDeleted()).isFalse();
    }

    @Test
    @DisplayName("REPLACE 父子都在文件里：不误拦，零删除")
    void replaceAllowsChildWhenParentAlsoInFile() {
        Task parent = saveExisting("000001", "父任务");
        saveChildExisting(parent, "000002", "子任务");
        reader.rows = List.of(
            List.of("编号", "名称", "父任务编号"),
            List.of("000002", "子任务", "000001"),
            List.of("000001", "父任务", ""));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.REPLACE, OWNER_ID);

        assertThat(result.diff().errors()).isEmpty();
        ImportApplyResult applied = service().apply(result.jobId(), result.previewToken(),
            OWNER_ID, true);
        assertThat(applied.deleted()).isZero();
    }

    @Test
    @DisplayName("REPLACE：文件里没有的任务软删，删除前先落备份")
    void replaceSoftDeletesAndBacksUp() {
        Task stale = saveExisting("000001", "库里待删");
        saveExisting("000002", "库里保留");
        reader.rows = List.of(
            List.of("编号", "名称"),
            List.of("000002", "库里保留"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.REPLACE, OWNER_ID);

        assertThat(result.diff().deletes()).extracting(ImportDiff.DiffItem::taskId)
            .containsExactly("000001");

        ImportApplyResult applied = service().apply(result.jobId(), result.previewToken(),
            OWNER_ID, true);
        assertThat(applied.deleted()).isEqualTo(1);
        assertThat(tasks.findById(stale.id()).orElseThrow().isDeleted()).isTrue();
        assertThat(storage.keys()).anyMatch(key -> key.contains("/backup-"));
        assertThat(audit.entries().get(0).afterData()).containsKey("backupToken");
    }

    @Test
    @DisplayName("REPLACE 只有计划负责人能用")
    void replaceRequiresOwner() {
        role = PlanRole.EDITOR;
        reader.rows = List.of(List.of("编号", "名称"), List.of("000001", "任务"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.REPLACE, OWNER_ID);

        assertThatThrownBy(() -> service().apply(result.jobId(), result.previewToken(),
            OWNER_ID, true))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30604);
    }

    @Test
    @DisplayName("REPLACE 没有二次确认一律拒绝")
    void replaceRequiresConfirmation() {
        reader.rows = List.of(List.of("编号", "名称"), List.of("000001", "任务"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.REPLACE, OWNER_ID);

        assertThatThrownBy(() -> service().apply(result.jobId(), result.previewToken(),
            OWNER_ID, false))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30611);
        assertThat(storage.keys()).noneMatch(key -> key.contains("/backup-"));
    }

    // ==================================================================
    // 应用：护栏与依赖顺序
    // ==================================================================

    @Test
    @DisplayName("差异里还有错行时不许应用")
    void refusesApplyWhenDiffHasErrors() {
        reader.rows = List.of(
            List.of("编号", "名称"),
            List.of("000001", "割接准备"),
            List.of("000001", "重复行"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThatThrownBy(() -> service().apply(result.jobId(), result.previewToken(),
            OWNER_ID, false))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30612);
    }

    @Test
    @DisplayName("导入任务不存在报 E30610")
    void rejectsUnknownJob() {
        assertThatThrownBy(() -> service().apply(404L, "token", OWNER_ID, false))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30610);
    }

    @Test
    @DisplayName("预览令牌取不到报 E30410")
    void rejectsUnknownPreviewToken() {
        ImportJob job = jobs.save(ImportJob.create(PLAN_ID, "f.xlsx", ImportStrategy.SKIP,
            OWNER_ID));

        assertThatThrownBy(() -> service().apply(job.id(), "no-such-token", OWNER_ID, false))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30410);
    }

    @Test
    @DisplayName("文件里子行写在父行前面也能建成父子关系")
    void createsParentsBeforeChildrenWhenOrderReversed() {
        reader.rows = List.of(
            List.of("编号", "名称", "父任务编号"),
            List.of("000002", "子任务", "000001"),
            List.of("000001", "父任务", ""));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);
        assertThat(result.diff().creates()).hasSize(2);

        ImportApplyResult applied = service().apply(result.jobId(), result.previewToken(),
            OWNER_ID, false);
        assertThat(applied.created()).isEqualTo(2);

        Task parent = tasks.findByTaskId("000001").orElseThrow();
        Task child = tasks.findByTaskId("000002").orElseThrow();
        assertThat(parent.parentId()).isNull();
        assertThat(child.parentId()).isEqualTo(parent.id());
        assertThat(child.wbsCode().value()).startsWith(parent.wbsCode().value() + ".");
        // 沿用外部编号后序列要补齐，否则下一个自动号可能撞上已导入的号
        assertThat(sequence.advancedTo).isEqualTo(2L);
    }

    @Test
    @DisplayName("父子成环：没有可建的行即整体拒绝")
    void rejectsCircularParentReferences() {
        reader.rows = List.of(
            List.of("编号", "名称", "父任务编号"),
            List.of("000001", "甲", "000002"),
            List.of("000002", "乙", "000001"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThatThrownBy(() -> service().apply(result.jobId(), result.previewToken(),
            OWNER_ID, false))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30222);
    }

    @Test
    @DisplayName("预览之后任务被改过：按版本冲突整批拒绝")
    void rejectsWhenTaskVersionChanged() {
        Task existing = saveExisting("000001", "库里原名");
        ImportDiff diff = new ImportDiff(PLAN_ID, ImportStrategy.UPDATE, List.of(),
            List.of(new ImportDiff.DiffItem("000001", existing.id(), "库里原名",
                Map.of("name", "文件新名"), Map.of(), existing.version() + 7)),
            List.of(), List.of(), List.of());
        ImportJob job = jobs.save(ImportJob.create(PLAN_ID, "f.xlsx", ImportStrategy.UPDATE,
            OWNER_ID).parsed(1, 0, List.of(), "token-v"));
        diffStore.put("import-diff:" + PLAN_ID, "token-v", diff,
            Duration.ofMinutes(5));

        assertThatThrownBy(() -> service().apply(job.id(), "token-v", OWNER_ID, false))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30220);
    }

    @Test
    @DisplayName("应用成功后任务置 APPLIED，令牌被消费")
    void marksJobAppliedAfterApply() {
        reader.rows = List.of(List.of("编号", "名称"), List.of("000001", "任务"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);
        service().apply(result.jobId(), result.previewToken(), OWNER_ID, false);

        assertThat(jobs.findById(result.jobId()).orElseThrow().status())
            .isEqualTo(ImportStatus.APPLIED);
        assertThat(diffStore.size()).isZero();
    }

    // ==================================================================
    // 切片 41：新建行的字段装配、删除路径与预览文案
    // ==================================================================

    @Test
    @DisplayName("新建行按文件写时间与工期：工期取文件值而非区间自然长度")
    void createAssignsTimeAndDurationFromFile() {
        reader.rows = List.of(
            List.of("编号", "名称", "计划开始", "计划结束", "工期(分钟)"),
            List.of("000001", "割接准备", "2026-12-15T08:00", "2026-12-15T10:00", 45));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);
        assertThat(result.errorCount()).isZero();
        service().apply(result.jobId(), result.previewToken(), OWNER_ID, false);

        Task created = tasks.findByTaskId("000001").orElseThrow();
        assertThat(created.planTime()).isNotNull();
        assertThat(created.planTime().start()).isEqualTo(Instant.parse("2026-12-15T00:00:00Z"));
        assertThat(created.planTime().finish()).isEqualTo(Instant.parse("2026-12-15T02:00:00Z"));
        // 区间自然长度是 120 分钟，文件写的是 45：以文件为准，否则导入后工期被撑大
        assertThat(created.duration().minutes()).isEqualTo(45);
    }

    @Test
    @DisplayName("只写日期的时间按导入时区当日零点解释（D-26 回归）")
    void createInterpretsDateOnlyAsMidnightInImportZone() {
        reader.rows = List.of(
            List.of("编号", "名称", "计划开始", "计划结束"),
            List.of("000001", "割接准备", "2026-12-15", "2026-12-16"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);
        assertThat(result.errorCount()).isZero();
        service().apply(result.jobId(), result.previewToken(), OWNER_ID, false);

        Task created = tasks.findByTaskId("000001").orElseThrow();
        // 2026-12-15 00:00 +08:00；按 UTC 或系统默认时区解释都会偏 8 小时
        assertThat(created.planTime().start()).isEqualTo(Instant.parse("2026-12-14T16:00:00Z"));
        assertThat(created.planTime().finish()).isEqualTo(Instant.parse("2026-12-15T16:00:00Z"));
    }

    @Test
    @DisplayName("只有结束时间变了也要算更新：起点相同不能漏判")
    void detectsFinishOnlyChange() {
        Task existing = saveExistingAt("000001", "割接准备",
            "2026-12-15T08:00", "2026-12-15T10:00");
        reader.rows = List.of(
            List.of("编号", "名称", "计划开始", "计划结束"),
            List.of("000001", "割接准备", "2026-12-15T08:00", "2026-12-15T11:00"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.UPDATE, OWNER_ID);

        assertThat(result.diff().updates()).hasSize(1);
        assertThat(result.diff().updates().get(0).changes())
            .containsEntry("plan_start", "2026-12-15T08:00")
            .containsEntry("plan_finish", "2026-12-15T11:00");

        service().apply(result.jobId(), result.previewToken(), OWNER_ID, false);
        assertThat(tasks.findById(existing.id()).orElseThrow().planTime().finish())
            .isEqualTo(Instant.parse("2026-12-15T03:00:00Z"));
    }

    @Test
    @DisplayName("预览里的时间文案与导入列同格式：零点写日期，带时间写日期时间")
    void previewFormatsTimeLikeImportColumns() {
        saveExistingAt("000001", "零点任务", "2026-12-15T00:00", "2026-12-16T00:00");
        saveExistingAt("000002", "分时任务", "2026-12-15T08:00", "2026-12-15T10:00");
        reader.rows = List.of(
            List.of("编号", "名称", "计划开始", "计划结束"),
            List.of("000001", "零点任务", "2026-12-15", "2026-12-16"),
            List.of("000002", "分时任务", "2026-12-15T08:00", "2026-12-15T10:00"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.UPDATE, OWNER_ID);

        // 文案格式不一致会让用户在预览里看到「改前改后一样」的差异行
        assertThat(result.diff().updates()).isEmpty();
        assertThat(result.diff().ignores()).extracting(ImportDiff.DiffItem::taskId)
            .containsExactlyInAnyOrder("000001", "000002");
        assertThat(result.diff().ignores()).filteredOn(i -> i.taskId().equals("000001"))
            .singleElement()
            .satisfies(i -> assertThat(i.before())
                .containsEntry("plan_start", "2026-12-15"));
        assertThat(result.diff().ignores()).filteredOn(i -> i.taskId().equals("000002"))
            .singleElement()
            .satisfies(i -> assertThat(i.before())
                .containsEntry("plan_start", "2026-12-15T08:00"));
    }

    @Test
    @DisplayName("进度字段写回状态：满 100 记已完成，未满记进行中")
    void progressMapsToStatus() {
        Task existing = saveExisting("000001", "割接准备");
        reader.rows = List.of(
            List.of("编号", "名称", "进度"),
            List.of("000001", "割接准备", 40));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.UPDATE, OWNER_ID);
        service().apply(result.jobId(), result.previewToken(), OWNER_ID, false);

        Task halfway = tasks.findById(existing.id()).orElseThrow();
        assertThat(halfway.progress()).isEqualTo(40);
        assertThat(halfway.status()).isEqualTo(TaskStatus.IN_PROGRESS);

        reader.rows = List.of(
            List.of("编号", "名称", "进度"),
            List.of("000001", "割接准备", 100));
        ImportUploadResult second = service().uploadAndParse(PLAN_ID, "b.xlsx",
            "x".getBytes(), ImportStrategy.UPDATE, OWNER_ID);
        service().apply(second.jobId(), second.previewToken(), OWNER_ID, false);

        Task done = tasks.findById(existing.id()).orElseThrow();
        assertThat(done.progress()).isEqualTo(100);
        assertThat(done.status()).isEqualTo(TaskStatus.DONE);
    }

    @Test
    @DisplayName("应用时未传令牌：回落到任务上记录的那一个")
    void fallsBackToJobPreviewToken() {
        reader.rows = List.of(List.of("编号", "名称"), List.of("000001", "任务"));
        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        ImportApplyResult applied = service().apply(result.jobId(), null, OWNER_ID, false);

        assertThat(applied.created()).isEqualTo(1);
    }

    @Test
    @DisplayName("任务上没有令牌又没传：报 E30410 而不是空令牌去取预览")
    void rejectsApplyWhenNoTokenAnywhere() {
        ImportJob job = jobs.save(ImportJob.create(PLAN_ID, "f.xlsx", ImportStrategy.SKIP,
            OWNER_ID));

        assertThatThrownBy(() -> service().apply(job.id(), "  ", OWNER_ID, false))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30410);
    }

    @Test
    @DisplayName("空文件按缺必填列拒绝，不能抛数组越界")
    void rejectsEmptySheetAsMissingColumns() {
        reader.rows = List.of();

        assertThatThrownBy(() -> service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30601);
    }

    @Test
    @DisplayName("只有格式没有内容的行跳过：不算错行也不算数据行")
    void skipsStyledBlankRows() {
        reader.rows = List.of(
            List.of("编号", "名称"),
            java.util.Arrays.<Object>asList(null, "  "),
            List.of("000001", "割接准备"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.errorCount()).isZero();
        assertThat(result.diff().creates()).hasSize(1);
        assertThat(jobs.findById(result.jobId()).orElseThrow().state().totalRows()).isEqualTo(1);
    }

    @Test
    @DisplayName("表头里有空单元格不影响定位（空列不参与匹配）")
    void locatesHeaderWithNullCell() {
        reader.rows = List.of(
            java.util.Arrays.<Object>asList("编号", null, "名称"),
            java.util.Arrays.<Object>asList("000001", "忽略", "割接准备"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.SKIP, OWNER_ID);

        assertThat(result.errorCount()).isZero();
        assertThat(result.diff().creates()).hasSize(1);
    }

    @Test
    @DisplayName("文件名没有扩展名时按 .xlsx 存")
    void fileNameWithoutExtensionDefaultsToXlsx() {
        reader.rows = List.of(List.of("编号", "名称"), List.of("000001", "任务"));

        service().uploadAndParse(PLAN_ID, "无扩展名", "x".getBytes(),
            ImportStrategy.SKIP, OWNER_ID);

        assertThat(storage.keys()).allMatch(key -> key.endsWith(".xlsx"));
    }

    // ==================================================================
    // 切片 41：删除路径的护栏（备份先于改动、版本冲突、任务已不在）
    // ==================================================================

    @Test
    @DisplayName("删除遇到版本冲突：整批拒绝且任务没被软删，备份已留")
    void deleteRejectsVersionConflict() {
        Task stale = saveExisting("000001", "库里待删");
        ImportDiff diff = new ImportDiff(PLAN_ID, ImportStrategy.REPLACE, List.of(), List.of(),
            List.of(), List.of(new ImportDiff.DiffItem("000001", stale.id(), "库里待删",
                Map.of(), Map.of(), stale.version() + 5)), List.of());
        ImportJob job = jobs.save(ImportJob.create(PLAN_ID, "f.xlsx", ImportStrategy.REPLACE,
            OWNER_ID).parsed(1, 0, List.of(), "token-d"));
        diffStore.put("import-diff:" + PLAN_ID, "token-d", diff, Duration.ofMinutes(5));

        assertThatThrownBy(() -> service().apply(job.id(), "token-d", OWNER_ID, true))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30220);
        assertThat(tasks.findById(stale.id()).orElseThrow().isDeleted()).isFalse();
        // 备份在改动之前做，所以即便整批失败，追回凭证也已经留下
        assertThat(storage.keys()).anyMatch(key -> key.contains("/backup-"));
    }

    @Test
    @DisplayName("删除的任务已经不在库里：报 E30222")
    void deleteReportsMissingTask() {
        ImportDiff diff = new ImportDiff(PLAN_ID, ImportStrategy.REPLACE, List.of(), List.of(),
            List.of(), List.of(new ImportDiff.DiffItem("000001", 999L, "早已删除",
                Map.of(), Map.of(), null)), List.of());
        ImportJob job = jobs.save(ImportJob.create(PLAN_ID, "f.xlsx", ImportStrategy.REPLACE,
            OWNER_ID).parsed(1, 0, List.of(), "token-x"));
        diffStore.put("import-diff:" + PLAN_ID, "token-x", diff, Duration.ofMinutes(5));

        assertThatThrownBy(() -> service().apply(job.id(), "token-x", OWNER_ID, true))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30222);
    }

    @Test
    @DisplayName("更新的任务已经不在库里：报 E30222")
    void updateReportsMissingTask() {
        ImportDiff diff = new ImportDiff(PLAN_ID, ImportStrategy.UPDATE, List.of(),
            List.of(new ImportDiff.DiffItem("000001", 999L, "早已删除",
                Map.of("name", "新名"), Map.of(), null)),
            List.of(), List.of(), List.of());
        ImportJob job = jobs.save(ImportJob.create(PLAN_ID, "f.xlsx", ImportStrategy.UPDATE,
            OWNER_ID).parsed(1, 0, List.of(), "token-u"));
        diffStore.put("import-diff:" + PLAN_ID, "token-u", diff, Duration.ofMinutes(5));

        assertThatThrownBy(() -> service().apply(job.id(), "token-u", OWNER_ID, false))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30222);
    }

    @Test
    @DisplayName("已完成任务通过导入改时间：预览即报错，不许静默覆盖")
    void rejectsTimeChangeOnFinishedTask() {
        Task done = saveExistingAt("000001", "已完成任务",
            "2026-12-15T08:00", "2026-12-15T10:00");
        done.changeStatus(TaskStatus.DONE, 100);
        tasks.save(done);
        reader.rows = List.of(
            List.of("编号", "名称", "计划开始", "计划结束"),
            List.of("000001", "已完成任务", "2026-12-16T08:00", "2026-12-16T10:00"));

        ImportUploadResult result = service().uploadAndParse(PLAN_ID, "a.xlsx",
            "x".getBytes(), ImportStrategy.UPDATE, OWNER_ID);

        assertThat(result.diff().errors()).singleElement()
            .satisfies(e -> assertThat(e.message()).contains("已完成任务不能通过导入改时间"));
        assertThatThrownBy(() -> service().apply(result.jobId(), result.previewToken(),
            OWNER_ID, false))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E30612);
        assertThat(tasks.findById(done.id()).orElseThrow().planTime().start())
            .isEqualTo(Instant.parse("2026-12-15T00:00:00Z"));
    }

    // ==================================================================
    // 装配
    // ==================================================================

    private ImportService service() {
        ImportApplyPorts ports = new ImportApplyPorts(jobs, planRepository(),
            memberRepository(), tasks, changeSets, audit, deps);
        return new ImportService(ports, reader, storage, diffStore,
            new WbsOrchestrator(tasks), snapshot -> "[]", sequence);
    }

    /** 造一条库里已有、带计划时间的任务（时间按导入时区的本地写法给出）。 */
    private Task saveExistingAt(String taskId, String name, String startLocal, String finishLocal) {
        Task task = saveExisting(taskId, name);
        task.changeTime(TimeRange.of(
            java.time.LocalDateTime.parse(startLocal).atZone(ImportService.IMPORT_ZONE).toInstant(),
            java.time.LocalDateTime.parse(finishLocal).atZone(ImportService.IMPORT_ZONE)
                .toInstant()), ChangeCause.IMPORT, true);
        tasks.save(task);
        return task;
    }

    /** 造一条库里已有的子任务（挂在给定父下）。 */
    private Task saveChildExisting(Task parent, String taskId, String name) {
        int sortNo = tasks.countChildren(PLAN_ID, parent.id()) + 1;
        Task child = Task.create(PLAN_ID, TaskId.of(taskId), name, parent.id(),
            parent.wbsCode().child(sortNo), sortNo);
        tasks.save(child);
        return child;
    }

    /** 造一条库里已有的任务（默认根层第一条）。 */
    private Task saveExisting(String taskId, String name) {
        int sortNo = tasks.countChildren(PLAN_ID, null) + 1;
        Task task = Task.create(PLAN_ID, TaskId.of(taskId), name, null,
            WbsCode.root(sortNo), sortNo);
        tasks.save(task);
        return task;
    }

    private static PlanRepository planRepository() {
        Plan plan = Plan.create("P001", "投产计划", "B1",
            TimeRange.of(Instant.parse("2026-12-14T00:00:00Z"),
                Instant.parse("2026-12-20T00:00:00Z")), OWNER_ID);
        // 真实仓储保存后才有主键；内存实现没回填，这里手工补上
        plan.restoreIdentity(PLAN_ID, plan.status(), plan.planVersion());
        return id -> PLAN_ID == id ? Optional.of(plan) : Optional.empty();
    }

    private PlanMemberRepository memberRepository() {
        return new PlanMemberRepository() {
            @Override
            public Optional<PlanRole> findRole(long planId, long userId) {
                return planId == PLAN_ID ? Optional.of(role) : Optional.empty();
            }

            @Override
            public java.util.List<com.bank.cutplan.plan.domain.PlanMember> listByPlan(long planId) {
                return java.util.List.of();
            }

            @Override
            public long insert(com.bank.cutplan.plan.domain.PlanMember member, long operatorId) {
                throw new UnsupportedOperationException("导入假仓储不写成员");
            }
        };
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


        private java.util.Set<String> keys() {
            return content.keySet();
        }
    }

    /** 假的文件读取器：直接给行。 */
    private static final class StubFileReader implements ImportFileReader {

        private List<List<Object>> rows = List.of();

        /** 非 null 时直接抛，模拟文件根本打不开。 */
        private RuntimeException failure;

        @Override
        public SheetData read(String fileToken) {
            if (failure != null) {
                throw failure;
            }
            return new SheetData(rows);
        }
    }

    /** 假的编号序列：只记被推进到哪个号。 */
    private static final class StubSequence implements TaskIdSequenceRepository {

        private long current = 0;
        private long advancedTo = 0;

        @Override
        public long nextValue() {
            return ++current;
        }

        @Override
        public long currentValue() {
            return current;
        }

        @Override
        public void advanceTo(long value) {
            if (value > current) {
                current = value;
                advancedTo = value;
            }
        }

        @Override
        public void resetTo(long value) {
            current = value;
        }
    }
}
