package com.bank.cutplan.infrastructure.io.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.application.io.ExportService;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.application.io.ImportApplyPorts;
import com.bank.cutplan.application.io.ImportApplyResult;
import com.bank.cutplan.application.io.ImportService;
import com.bank.cutplan.application.io.ImportUploadResult;
import com.bank.cutplan.infrastructure.audit.persistence.AuditLogMapper;
import com.bank.cutplan.infrastructure.audit.persistence.MyBatisAuditLogRepository;
import com.bank.cutplan.infrastructure.excel.DefaultPlanExporter;
import com.bank.cutplan.infrastructure.excel.PoiTemplateRenderer;
import com.bank.cutplan.infrastructure.schedule.persistence.JacksonBaselineSnapshotWriter;
import com.bank.cutplan.infrastructure.mq.JacksonMessagePayloadEncoder;
import com.bank.cutplan.infrastructure.mq.MyBatisMessageTable;
import com.bank.cutplan.infrastructure.mq.OutboxMapper;
import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanMemberRepository;
import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanRepository;
import com.bank.cutplan.infrastructure.plan.persistence.PlanMapper;
import com.bank.cutplan.infrastructure.plan.persistence.PlanMemberMapper;
import com.bank.cutplan.infrastructure.schedule.persistence.ChangeSetMapper;
import com.bank.cutplan.infrastructure.schedule.persistence.MyBatisChangeSetRepository;
import com.bank.cutplan.infrastructure.support.InfrastructureJson;
import com.bank.cutplan.infrastructure.task.persistence.DependencyMapper;
import com.bank.cutplan.infrastructure.task.persistence.MyBatisDependencyRepository;
import com.bank.cutplan.infrastructure.task.persistence.MyBatisTaskRepository;
import com.bank.cutplan.infrastructure.task.persistence.TaskIdMapper;
import com.bank.cutplan.infrastructure.task.persistence.TaskMapper;
import com.bank.cutplan.io.domain.model.ExportStatus;
import com.bank.cutplan.io.domain.model.ImportDiff;
import com.bank.cutplan.io.domain.model.ImportStrategy;
import com.bank.cutplan.io.domain.repository.PlanExporter;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.schedule.domain.repository.PreviewStore;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import com.bank.cutplan.task.domain.service.WbsOrchestrator;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * S4 端到端验收（T-S4-10）：真实 xlsx 导入 → 落库 → 导出真实 xlsx。
 *
 * <p>为什么必须用真库真文件：这条链路的缺陷几乎全长在接缝上——表头归一与列下标、
 * 编号序列与文件里的号、WBS 重排与 sort_no、jsonb 与对象存储的往返。
 * 任何一段换成替身都会把这些接缝抹平，剩下能验的只有「方法被调用过」。
 *
 * <p>用默认模板（templateId 为空）而不是预置模板行：验收要的是「不依赖任何前期数据
 * 也能走通」，预置模板等于把环境假设藏进测试。
 */
class ImportExportEndToEndIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();
    private static final long OPERATOR = 90001L;

    private static SqlSessionFactory factory;
    private static Path storageDir;

    private SqlSession session;
    private ImportService importService;
    private ExportService exportService;
    private DefaultPlanExporter exporter;
    private LocalObjectStorage storage;
    private long planId;

    @BeforeAll
    static void initSchema() throws Exception {
        Flyway.configure()
            .dataSource(URL, USER, PASSWORD)
            .locations("classpath:db/migration")
            .baselineOnMigrate(true)
            .load()
            .migrate();
        storageDir = Files.createTempDirectory("cutplan-e2e");
        factory = buildFactory();
    }

    @BeforeEach
    void setUp() throws Exception {
        resetTables();
        planId = insertPlanAndOwner();
        storage = new LocalObjectStorage(storageDir.toString());
        session = factory.openSession();
        TaskRepository tasks = taskRepository();
        importService = new ImportService(
            new ImportApplyPorts(
                new MyBatisImportJobRepository(session.getMapper(ImportJobMapper.class),
                    InfrastructureJson.mapper()),
                new MyBatisPlanRepository(session.getMapper(PlanMapper.class)),
                memberRepository(), tasks,
                new MyBatisChangeSetRepository(session.getMapper(ChangeSetMapper.class)),
                new MyBatisAuditLogRepository(session.getMapper(AuditLogMapper.class)),
                new MyBatisDependencyRepository(session.getMapper(DependencyMapper.class))),
            new PoiImportFileReader(storage), storage, new InMemoryPreviewStore(),
            new WbsOrchestrator(tasks),
            new JacksonBaselineSnapshotWriter(InfrastructureJson.mapper()),
            new TaskIdMapper.SequenceRepo(session.getMapper(TaskIdMapper.class)));
        exporter = new DefaultPlanExporter(tasks, null, storage, new PoiTemplateRenderer());
        exportService = new ExportService(
            new MyBatisExportJobRepository(session.getMapper(ExportJobMapper.class)),
            new MyBatisMessageTable(session.getMapper(OutboxMapper.class)),
            new JacksonMessagePayloadEncoder(InfrastructureJson.mapper()), exporter, storage,
            memberRepository());
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.rollback();
            session.close();
        }
    }

    @Test
    @DisplayName("导入三行新任务后 WBS 落库自洽，再导出成 xlsx 能读回全部行")
    void importThenExport() {
        ImportUploadResult upload = importService.uploadAndParse(planId, "e2e.xlsx",
            buildImportFile(), ImportStrategy.SKIP, OPERATOR);
        assertThat(upload.errorCount()).isZero();
        assertThat(upload.diff().creates()).hasSize(3);

        ImportApplyResult applied = importService.apply(upload.jobId(), upload.previewToken(),
            OPERATOR, true);
        session.commit();
        assertThat(applied.created()).isEqualTo(3);

        List<Task> tasks = taskRepository().findByPlan(planId);
        assertThat(tasks).hasSize(3);
        Map<String, Task> byId = new HashMap<>();
        tasks.forEach(t -> byId.put(t.taskId().value(), t));
        String parentWbs = byId.get("100002").wbsCode().value();
        assertThat(byId.get("100003").wbsCode().value()).startsWith(parentWbs + ".");
        assertThat(tasks.stream().map(t -> t.wbsCode().value()).distinct()).hasSize(3);

        long jobId = exportService.start(planId, null, OPERATOR).id();
        exportService.begin(jobId);
        PlanExporter.ExportResult result = exporter.export(planId, null);
        exportService.complete(jobId, result.fileToken(), result.totalRows());
        session.commit();

        assertThat(result.totalRows()).isEqualTo(3);
        assertThat(exportService.status(jobId).status()).isEqualTo(ExportStatus.SUCCEEDED);
        assertThat(dataRowCount(result.fileToken())).isEqualTo(3);
    }

    @Test
    @DisplayName("文件里有一行缺任务名称时整批拒绝，一行都不落库")
    void rejectsFileWithBadRow() {
        ImportUploadResult upload = importService.uploadAndParse(planId, "bad.xlsx",
            buildBrokenFile(), ImportStrategy.SKIP, OPERATOR);

        assertThat(upload.errorCount()).isEqualTo(1);
        // 有错行时差异里仍会列出可创建的行，但 apply 必须整批拒绝（E30612），
        // 否则写下去的就是半对的数据
        assertThat(upload.diff().creates()).hasSize(1);
        assertThatThrownBy(() -> importService.apply(upload.jobId(), upload.previewToken(),
            OPERATOR, true)).isInstanceOf(BusinessException.class);
        assertThat(taskRepository().findByPlan(planId)).isEmpty();
    }

    // ------------------------------------------------------------------
    // 取数装配
    // ------------------------------------------------------------------

    private TaskRepository taskRepository() {
        return new MyBatisTaskRepository(session.getMapper(TaskMapper.class));
    }

    private PlanMemberRepository memberRepository() {
        return new MyBatisPlanMemberRepository(session.getMapper(PlanMemberMapper.class));
    }

    private int dataRowCount(String fileToken) {
        byte[] content = storage.get(fileToken);
        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(content))) {
            Sheet sheet = wb.getSheetAt(0);
            int rows = 0;
            for (int i = sheet.getFirstRowNum() + 1; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row != null && row.getCell(0) != null
                    && !row.getCell(0).getStringCellValue().isBlank()) {
                    rows++;
                }
            }
            return rows;
        } catch (Exception e) {
            throw new IllegalStateException("导出文件读取失败", e);
        }
    }

    // ------------------------------------------------------------------
    // 测试数据与环境
    // ------------------------------------------------------------------

    private static SqlSessionFactory buildFactory() throws Exception {
        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver", URL, USER, PASSWORD);
        Configuration cfg = new Configuration(
            new Environment("it", new JdbcTransactionFactory(), ds));
        for (Class<?> mapper : List.of(PlanMapper.class, PlanMemberMapper.class,
            TaskMapper.class, ChangeSetMapper.class, AuditLogMapper.class,
            ImportJobMapper.class, ExportJobMapper.class, OutboxMapper.class,
            TaskIdMapper.class, DependencyMapper.class)) {
            if (!cfg.hasMapper(mapper)) {
                cfg.addMapper(mapper);
            }
        }
        loadXml(cfg, "mapper/TaskMapper.xml");
        return new SqlSessionFactoryBuilder().build(cfg);
    }

    private static void loadXml(Configuration cfg, String resource) {
        try (InputStream in = ImportExportEndToEndIT.class.getClassLoader()
            .getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("找不到映射文件 " + resource);
            }
            new XMLMapperBuilder(in, cfg, resource, cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("映射文件加载失败 " + resource, e);
        }
    }

    private static void resetTables() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("TRUNCATE task, dependency, sch_change_set, sch_change_item,"
                + " sch_baseline, plan_member, plan_calendar, plan, task_id_void,"
                + " wbs_change_log, audit_log, io_import_job, io_export_template,"
                + " io_mapping_config, msg_outbox CASCADE");
            st.execute("DELETE FROM export_job");
        }
    }

    private static long insertPlanAndOwner() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            long id = 0L;
            try (ResultSet rs = st.executeQuery("INSERT INTO plan(plan_code, plan_name,"
                + " batch_no, cutover_start, cutover_finish, calendar_id, status,"
                + " created_by, updated_by) VALUES ('E2E-1', '端到端验收', 'B1', now(),"
                + " now() + interval '8 hour', 1, 'DRAFT', " + OPERATOR + ", " + OPERATOR
                + ") RETURNING id")) {
                if (rs.next()) {
                    id = rs.getLong(1);
                }
            }
            st.execute("INSERT INTO plan_member(plan_id, user_id, role, created_by) VALUES ("
                + id + ", " + OPERATOR + ", 'OWNER', " + OPERATOR + ")");
            return id;
        }
    }

    /** 三行：两行顶级 + 一行挂在 100002 下。编号用 6 位，与 char(6) 对齐。 */
    private static byte[] buildImportFile() {
        return xlsx(new String[][] {
            {"任务编号", "任务名称", "父任务编号", "工期"},
            {"100001", "停机窗口准备", "", "60"},
            {"100002", "核心系统切流", "", "120"},
            {"100003", "切流前置检查", "100002", "30"},
        });
    }

    /** 第二行缺名称：整批应被拒绝。 */
    private static byte[] buildBrokenFile() {
        return xlsx(new String[][] {
            {"任务编号", "任务名称", "父任务编号", "工期"},
            {"100001", "停机窗口准备", "", "60"},
            {"100002", "", "", "120"},
        });
    }

    private static byte[] xlsx(String[][] rows) {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out =
                 new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("任务");
            for (int r = 0; r < rows.length; r++) {
                Row row = sheet.createRow(r);
                for (int c = 0; c < rows[r].length; c++) {
                    row.createCell(c).setCellValue(rows[r][c]);
                }
            }
            wb.write(out);
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("构造导入文件失败", e);
        }
    }

    /** 导入预览的内存实现：端到端里没有 Redis，令牌语义按端口约定实现即可。 */
    private static final class InMemoryPreviewStore implements PreviewStore<ImportDiff> {

        private final Map<String, ImportDiff> store = new HashMap<>();

        @Override
        public void put(String scope, String token, ImportDiff payload, Duration ttl) {
            store.put(scope + ":" + token, payload);
        }

        @Override
        public Optional<ImportDiff> take(String scope, String token) {
            return Optional.ofNullable(store.remove(scope + ":" + token));
        }

        @Override
        public Optional<ImportDiff> peek(String scope, String token) {
            return Optional.ofNullable(store.get(scope + ":" + token));
        }
    }
}