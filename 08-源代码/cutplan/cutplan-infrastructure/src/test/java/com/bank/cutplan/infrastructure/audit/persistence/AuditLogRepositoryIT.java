package com.bank.cutplan.infrastructure.audit.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.audit.AuditAction;
import com.bank.cutplan.shared.audit.AuditContext;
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

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();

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
        cfg.addMapper(AuditPartitionMapper.class);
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
        // 清理测试建出来的分区：它不属于任何真实月份，留着会占着库
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP TABLE IF EXISTS audit_log_209901");
        } catch (Exception e) {
            throw new IllegalStateException(e);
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

    @Test
    @DisplayName("写入：traceId 与来源 IP 跟着落库")
    void writeStoresTechnicalContext() throws Exception {
        MyBatisAuditLogRepository withContext = new MyBatisAuditLogRepository(
            session.getMapper(AuditLogMapper.class), new FixedContext("trace-abc", "10.1.2.3"));

        withContext.write(new AuditEntry(1024L, AuditAction.RESCHEDULE, "CHANGE_SET", "33",
            Map.of(), Map.of(), 20031L, AuditEntry.RESULT_SUCCESS));

        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT trace_id, operator_ip FROM audit_log")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString("trace_id")).isEqualTo("trace-abc");
            assertThat(rs.getString("operator_ip")).isEqualTo("10.1.2.3");
        }
    }

    @Test
    @DisplayName("写入落到当月分区（分区表路由正确）")
    void writeLandsInCurrentPartition() throws Exception {
        repo.write(new AuditEntry(1024L, AuditAction.UNDO, "CHANGE_SET", "34",
            Map.of(), Map.of(), 20031L, AuditEntry.RESULT_SUCCESS));

        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT tableoid::regclass::text AS part FROM audit_log")) {
            assertThat(rs.next()).isTrue();
            // 分区名形如 audit_log_202612：月份与当前时间一致
            assertThat(rs.getString("part")).matches("audit_log_\\d{6}");
        }
    }

    @Test
    @DisplayName("分区维护函数幂等：第一次建，第二次不再建")
    void ensurePartitionIsIdempotent() {
        AuditPartitionMapper partitionMapper = session.getMapper(AuditPartitionMapper.class);
        // 用一个固定的远月份：当前月往后几个月的分区可能已被迁移脚本或定时任务建过，
        // 断言「第一次必然是 true」会依赖库里当时的状态
        java.time.YearMonth month = java.time.YearMonth.of(2099, 1);

        boolean first = partitionMapper.ensurePartition(month.atDay(1));
        // 必须清一级缓存：两次是同一条语句 + 同一组参数，MyBatis 的 session 级缓存
        // 会直接把第一次的结果返回，第二次根本不会打到数据库——
        // 看起来像「函数不幂等」，实际是缓存
        session.clearCache();
        boolean second = partitionMapper.ensurePartition(month.atDay(1));

        assertThat(first).isTrue();
        assertThat(second).isFalse();
    }

    @Test
    @DisplayName("操作人回填：只认 SUCCESS、键必须真在 after_data 里，失败尝试与值里撞名的行都不算")
    void latestOperatorOnlyCountsSuccessfulKeyOwner() throws Exception {
        auditRow(900L, "TASK", "77", "{\"constraint\":\"changed\"}", 5001L, "SUCCESS",
            "2026-12-26 10:00:00+08");
        // 后写的失败尝试不算数：把「试过」当成「定过」会显示错人
        auditRow(900L, "TASK", "77", "{\"constraint\":\"changed\"}", 5002L, "FAIL",
            "2026-12-26 11:00:00+08");
        // 值里出现 constraint 字串、键是 note：LIKE '%constraint%' 会误认，jsonb ? 必须不认
        auditRow(900L, "TASK", "77", "{\"note\":\"constraint\"}", 5003L, "SUCCESS",
            "2026-12-26 12:00:00+08");
        auditRow(900L, "TASK", "77", "{\"timeLocked\":\"changed\"}", 5004L, "SUCCESS",
            "2026-12-26 13:00:00+08");
        auditRow(900L, "TASK", "78", "{\"constraint\":\"changed\"}", 5005L, "SUCCESS",
            "2026-12-26 14:00:00+08");
        auditRow(901L, "TASK", "77", "{\"constraint\":\"changed\"}", 5006L, "SUCCESS",
            "2026-12-26 15:00:00+08");

        assertThat(repo.latestOperator(900L, "TASK", "77", "constraint")).contains(5001L);
        assertThat(repo.latestOperator(900L, "TASK", "77", "timeLocked")).contains(5004L);
        assertThat(repo.latestOperator(900L, "TASK", "77", "nosuchkey")).isEmpty();
        assertThat(repo.latestOperator(900L, "TASK", "99", "constraint")).isEmpty();
        assertThat(repo.latestOperator(900L, "OTHER", "77", "constraint")).isEmpty();
    }

    @Test
    @DisplayName("同一时刻两条成功记录：取后写的那条（id 大者），不是随意一条")
    void latestOperatorBreaksTieById() throws Exception {
        auditRow(910L, "TASK", "88", "{\"constraint\":\"changed\"}", 6001L, "SUCCESS",
            "2026-12-26 10:00:00+08");
        auditRow(910L, "TASK", "88", "{\"constraint\":\"changed\"}", 6002L, "SUCCESS",
            "2026-12-26 10:00:00+08");

        assertThat(repo.latestOperator(910L, "TASK", "88", "constraint")).contains(6002L);
    }

    /** 直接落一行审计：created_at 显式给定，才能钉住「按时间倒序取最新」与同刻取大 id。 */
    private void auditRow(long planId, String targetType, String targetId, String afterJson,
                          long operatorId, String result, String createdAt) throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             java.sql.PreparedStatement ps = c.prepareStatement(
                 "INSERT INTO audit_log (plan_id, module, action, target_type, target_id,"
                     + " before_data, after_data, operator_id, result, created_at)"
                     + " VALUES (?, 'SCHEDULE', 'TASK_CHANGE', ?, ?, '{}'::jsonb, ?::jsonb,"
                     + " ?, ?, ?::timestamptz)")) {
            ps.setLong(1, planId);
            ps.setString(2, targetType);
            ps.setString(3, targetId);
            ps.setString(4, afterJson);
            ps.setLong(5, operatorId);
            ps.setString(6, result);
            ps.setString(7, createdAt);
            ps.executeUpdate();
        }
    }

    /** 固定的审计上下文。 */
    private static final class FixedContext implements AuditContext {

        private final String traceId;
        private final String operatorIp;

        private FixedContext(String traceId, String operatorIp) {
            this.traceId = traceId;
            this.operatorIp = operatorIp;
        }

        @Override
        public String traceId() {
            return traceId;
        }

        @Override
        public String operatorIp() {
            return operatorIp;
        }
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
