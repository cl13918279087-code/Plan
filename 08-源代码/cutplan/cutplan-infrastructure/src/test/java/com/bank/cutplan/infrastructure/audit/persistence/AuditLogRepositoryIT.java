package com.bank.cutplan.infrastructure.audit.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.audit.AuditAction;
import com.bank.cutplan.shared.audit.AuditEntry;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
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
 * 审计日志仓储集成测试（T-S2-10），跑真实 PostgreSQL。
 *
 * <p>要验的是两件只有真库才能确认的事：jsonb 列能写进结构化数据，
 * 以及审计表的「只追加」触发器确实拦得住改与删——那是审计链可信的前提。
 */
class AuditLogRepositoryIT {

    private static final String URL = System.getProperty("it.db.url",
        "jdbc:postgresql://localhost:5432/cutplan_test");
    private static final String USER = System.getProperty("it.db.user", "clzxr");
    private static final String PASSWORD = System.getProperty("it.db.password", "cutplan_dev");

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MyBatisAuditLogRepository repo;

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
        try (InputStream in = AuditLogRepositoryIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        cfg.addMapper(AuditLogMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            // 审计表是只追加的（行级触发器拦 DELETE/UPDATE），只能用 TRUNCATE 清
            st.execute("TRUNCATE audit_log");
        }
        session = factory.openSession(true);
        repo = new MyBatisAuditLogRepository(session.getMapper(AuditLogMapper.class));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    @DisplayName("写入：模块、动作、jsonb 数据都落库")
    void writeStoresEntry() throws Exception {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("taskPk", 88245L);
        before.put("field", "plan_start");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("changeSetId", 31L);

        repo.write(new AuditEntry(1024L, AuditAction.RESCHEDULE, "CHANGE_SET", "31",
            before, after, 20031L, AuditEntry.RESULT_SUCCESS));

        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT module, action, target_type, target_id,"
                 + " before_data, after_data, operator_id, result FROM audit_log")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString("module")).isEqualTo("SCHEDULE");
            assertThat(rs.getString("action")).isEqualTo("RESCHEDULE");
            assertThat(rs.getString("target_type")).isEqualTo("CHANGE_SET");
            assertThat(rs.getString("before_data")).contains("plan_start");
            assertThat(rs.getString("after_data")).contains("changeSetId");
            assertThat(rs.getLong("operator_id")).isEqualTo(20031L);
            assertThat(rs.getString("result")).isEqualTo("SUCCESS");
        }
    }

    @Test
    @DisplayName("只追加：改与删都被触发器拦下")
    void auditLogIsAppendOnly() {
        repo.write(new AuditEntry(1024L, AuditAction.UNDO, "CHANGE_SET", "32",
            Map.of(), Map.of(), 20031L, AuditEntry.RESULT_SUCCESS));

        assertThatThrownBy(() -> updateAudit()).hasMessageContaining("append-only");
        assertThatThrownBy(() -> deleteAudit()).hasMessageContaining("append-only");
    }

    private void updateAudit() {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("UPDATE audit_log SET result = 'FAIL'");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void deleteAudit() {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DELETE FROM audit_log");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
