package com.bank.cutplan.infrastructure.io.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.io.domain.model.ExportJob;
import com.bank.cutplan.io.domain.model.ExportStatus;
import com.bank.cutplan.io.domain.repository.ExportJobRepository;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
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
 * 导出任务仓储集成测试（T-S4-03），跑真实 PostgreSQL。
 *
 * <p>要验的是「状态推进不会被跳着写」：条件更新
 * {@code WHERE id = ? AND status = <合法原状态>} 是防两个 worker 同时推进同一任务的关键。
 */
class ExportJobRepositoryIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();

    private static SqlSessionFactory factory;

    private SqlSession session;
    private ExportJobRepository repo;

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
        try (InputStream in = ExportJobRepositoryIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        cfg.addMapper(ExportJobMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DELETE FROM export_job");
        }
        session = factory.openSession(true);
        repo = new MyBatisExportJobRepository(session.getMapper(ExportJobMapper.class));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    @DisplayName("插入任务：主键回填，状态为待渲染")
    void insertJob() {
        ExportJob saved = repo.save(ExportJob.create(1024L, 7L, 1001L));

        assertThat(saved.id()).isNotNull();
        ExportJob loaded = repo.findById(saved.id()).orElseThrow();
        assertThat(loaded.status()).isEqualTo(ExportStatus.PENDING);
        assertThat(loaded.planId()).isEqualTo(1024L);
        assertThat(loaded.templateId()).isEqualTo(7L);
    }

    @Test
    @DisplayName("状态推进：待渲染 → 渲染中 → 已完成")
    void stateAdvances() {
        ExportJob saved = repo.save(ExportJob.create(1024L, null, 1001L));

        repo.save(saved.start());
        assertThat(repo.findById(saved.id()).orElseThrow().status())
            .isEqualTo(ExportStatus.RENDERING);

        repo.save(repo.findById(saved.id()).orElseThrow().succeed("exports/1/a.xlsx", 42));
        ExportJob done = repo.findById(saved.id()).orElseThrow();
        assertThat(done.status()).isEqualTo(ExportStatus.SUCCEEDED);
        assertThat(done.fileToken()).isEqualTo("exports/1/a.xlsx");
        assertThat(done.totalRows()).isEqualTo(42);
    }

    @Test
    @DisplayName("重复推进同一状态不会覆盖已写入的结果")
    void repeatedAdvanceIsIgnored() {
        ExportJob saved = repo.save(ExportJob.create(1024L, null, 1001L));
        repo.save(saved.start());
        repo.save(repo.findById(saved.id()).orElseThrow().succeed("exports/1/a.xlsx", 42));

        // 直接构造一个「已完成」的目标状态再存一次：领域状态机已经在上一层拦住了
        // 「已完成再成功」这种非法流转，所以这里要绕过它，验的是仓储的条件更新
        // （原状态条件是 RENDERING，而库里已是 SUCCEEDED，受影响行数应为 0）
        ExportJob current = repo.findById(saved.id()).orElseThrow();
        ExportJob overwrite = ExportJob.restore(current.id(), current.request(),
            new ExportJob.State(ExportStatus.SUCCEEDED, "exports/1/other.xlsx", 7, null,
                current.state().finishedAt()), current.created());
        repo.save(overwrite);

        ExportJob loaded = repo.findById(saved.id()).orElseThrow();
        assertThat(loaded.status()).isEqualTo(ExportStatus.SUCCEEDED);
        assertThat(loaded.fileToken()).isEqualTo("exports/1/a.xlsx");
        assertThat(loaded.totalRows()).isEqualTo(42);
    }

    @Test
    @DisplayName("失败任务记失败原因")
    void failedJobStoresReason() {
        ExportJob saved = repo.save(ExportJob.create(1024L, null, 1001L));
        repo.save(saved.start());
        repo.save(repo.findById(saved.id()).orElseThrow().fail("模板缺列"));

        ExportJob loaded = repo.findById(saved.id()).orElseThrow();
        assertThat(loaded.status()).isEqualTo(ExportStatus.FAILED);
        assertThat(loaded.errorMessage()).isEqualTo("模板缺列");
        assertThat(loaded.state().finishedAt()).isNotNull();
    }

    @Test
    @DisplayName("创建时间用应用侧给的时刻，不依赖数据库默认")
    void createdAtKeepsGivenInstant() {
        ExportJob saved = repo.save(ExportJob.create(1024L, null, 1001L));

        ExportJob loaded = repo.findById(saved.id()).orElseThrow();
        assertThat(loaded.created().at()).isNotNull();
        assertThat(loaded.created().by()).isEqualTo(1001L);
        assertThat(loaded.created().at()).isBeforeOrEqualTo(Instant.now());
    }
}
