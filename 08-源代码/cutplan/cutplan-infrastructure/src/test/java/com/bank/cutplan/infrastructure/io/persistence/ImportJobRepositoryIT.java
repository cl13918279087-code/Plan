package com.bank.cutplan.infrastructure.io.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.io.domain.model.ImportJob;
import com.bank.cutplan.io.domain.model.ImportRowError;
import com.bank.cutplan.io.domain.model.ImportStatus;
import com.bank.cutplan.io.domain.model.ImportStrategy;
import com.bank.cutplan.io.domain.repository.ImportJobRepository;
import com.bank.cutplan.infrastructure.support.InfrastructureJson;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导入任务仓储集成测试（T-S4-04），跑真实 PostgreSQL。
 *
 * <p>盯住 jsonb 的往返：行错误存成 jsonb 再读回来，
 * 如果忘了 {@code ::text} 或者忘了显式 CAST，映射会直接报错或写出 null。
 */
class ImportJobRepositoryIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();

    private static SqlSessionFactory factory;

    private SqlSession session;
    private ImportJobRepository repo;

    @BeforeAll
    static void initSchema() {
        Flyway.configure()
            .dataSource(URL, USER, PASSWORD)
            .locations("classpath:db/migration")
            .baselineOnMigrate(true)
            .load()
            .migrate();

        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver", URL, USER, PASSWORD);
        Configuration cfg = new Configuration(
            new Environment("test", new JdbcTransactionFactory(), ds));
        try (InputStream in = ImportJobRepositoryIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        cfg.addMapper(ImportJobMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DELETE FROM io_import_job");
        }
        session = factory.openSession(true);
        repo = new MyBatisImportJobRepository(session.getMapper(ImportJobMapper.class),
            InfrastructureJson.mapper());
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    @DisplayName("插入任务：主键回填，策略与状态正确")
    void insertJob() {
        ImportJob saved = repo.save(ImportJob.create(1024L, "imports/1/a.xlsx",
            ImportStrategy.UPDATE, 1001L));

        assertThat(saved.id()).isNotNull();
        ImportJob loaded = repo.findById(saved.id()).orElseThrow();
        assertThat(loaded.status()).isEqualTo(ImportStatus.PENDING);
        assertThat(loaded.strategy()).isEqualTo(ImportStrategy.UPDATE);
        assertThat(loaded.planId()).isEqualTo(1024L);
    }

    @Test
    @DisplayName("行错误按 jsonb 往返")
    void errorsRoundTrip() {
        ImportJob saved = repo.save(ImportJob.create(1024L, "imports/1/a.xlsx",
            ImportStrategy.SKIP, 1001L));
        List<ImportRowError> errors = List.of(
            new ImportRowError(3, "duration_minutes", "不是数字：2.5 天"),
            new ImportRowError(7, "task_id", "编号 000001 在文件中重复"));

        repo.save(saved.parsed(10, 2, errors, "tok-123"));

        ImportJob loaded = repo.findById(saved.id()).orElseThrow();
        assertThat(loaded.errors()).hasSize(2);
        assertThat(loaded.errors().get(0).row()).isEqualTo(3);
        assertThat(loaded.errors().get(0).message()).contains("不是数字");
        assertThat(loaded.errors().get(1).row()).isEqualTo(7);
        assertThat(loaded.state().totalRows()).isEqualTo(10);
        assertThat(loaded.state().errorRows()).isEqualTo(2);
        assertThat(loaded.previewToken()).isEqualTo("tok-123");
        assertThat(loaded.status()).isEqualTo(ImportStatus.PREVIEW);
    }

    @Test
    @DisplayName("失败任务也留得下失败原因")
    void failedJobKeepsReason() {
        ImportJob saved = repo.save(ImportJob.create(1024L, "imports/1/a.xlsx",
            ImportStrategy.SKIP, 1001L));

        repo.save(saved.failed(List.of(new ImportRowError(1, "task_id", "编号不能为空"))));

        ImportJob loaded = repo.findById(saved.id()).orElseThrow();
        assertThat(loaded.status()).isEqualTo(ImportStatus.FAILED);
        assertThat(loaded.errors()).hasSize(1);
    }

    @Test
    @DisplayName("errors 列为 NULL：读成空列表（建任务时还没解析，这是初始形态）")
    void nullErrorsColumn() throws Exception {
        long id = insertRawRow("NULL");

        ImportJob loaded = repo.findById(id).orElseThrow();

        assertThat(loaded.errors()).isEmpty();
        assertThat(loaded.status()).isEqualTo(ImportStatus.PENDING);
    }

    @Test
    @DisplayName("errors 存成空数组：读成空列表，不当成「有错误」")
    void emptyErrorsArray() throws Exception {
        long id = insertRawRow("'[]'::jsonb");

        assertThat(repo.findById(id).orElseThrow().errors()).isEmpty();
    }

    @Test
    @DisplayName("errors 里塞了不是数组的 JSON：明确抛反序列化失败，不静默当空（否则错误行凭空消失）")
    void malformedErrorsFailsLoudly() throws Exception {
        long id = insertRawRow("'\"oops\"'::jsonb");

        assertThatThrownBy(() -> repo.findById(id).orElseThrow())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("反序列化");
    }

    /**
     * 直接插一行，绕开领域对象造出「历史/脏数据」形态。
     *
     * <p>{@code created_at} / {@code created_by} 在 DDL 里是 NOT NULL，
     * 所以「创建时间为空」这条读分支在真库上造不出来（已登记为不可达）。
     */
    private long insertRawRow(String errors) throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            try (var rs = st.executeQuery("INSERT INTO io_import_job (plan_id, file_token,"
                + " status, strategy, total_rows, error_rows, errors, created_at, created_by)"
                + " VALUES (1024, 'imports/1/a.xlsx', 'PENDING', 'SKIP', 0, 0, " + errors
                + ", now(), 1001) RETURNING id")) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    @Test
    @DisplayName("按主键取不到时返回空")
    void findUnknownReturnsEmpty() {
        assertThat(repo.findById(999999L)).isEmpty();
    }
}
