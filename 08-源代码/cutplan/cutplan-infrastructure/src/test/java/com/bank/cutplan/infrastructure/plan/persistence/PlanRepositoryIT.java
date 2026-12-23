package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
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
 * 计划读取集成测试（T-S1-09 的依赖）。
 *
 * <p>只验一件事：库里的状态/版本/备注能不能被忠实还原成领域对象。
 * 还原错了，任务侧的状态闸门就会拿错状态放行。
 */
class PlanRepositoryIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();

    private static SqlSessionFactory factory;
    private SqlSession session;
    private MyBatisPlanRepository repo;

    @BeforeAll
    static void init() {
        Flyway.configure().dataSource(URL, USER, PASSWORD)
            .locations("classpath:db/migration").baselineOnMigrate(true).load().migrate();

        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver", URL, USER, PASSWORD);
        Configuration cfg = new Configuration(new Environment("test", new JdbcTransactionFactory(), ds));
        try (InputStream in = PlanRepositoryIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        cfg.addMapper(PlanMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("TRUNCATE task CASCADE");
            st.execute("DELETE FROM plan_calendar");
            st.execute("DELETE FROM plan_member");
            st.execute("DELETE FROM plan");
        }
        session = factory.openSession();
        repo = new MyBatisPlanRepository(session.getMapper(PlanMapper.class));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    @DisplayName("状态、版本、窗口、备注都能还原")
    void restoreAllFields() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("INSERT INTO plan (id, plan_code, plan_name, batch_no, cutover_start,"
                + " cutover_finish, calendar_id, status, plan_version, remark, created_by, updated_by)"
                + " VALUES (7, 'P-7', '第七批', 'B-7', '2026-12-20T00:00:00Z',"
                + " '2026-12-21T00:00:00Z', 1, 'APPROVED', 3, '备注', 0, 0)");
        }

        Plan plan = repo.findById(7L).orElseThrow();
        assertThat(plan.planCode()).isEqualTo("P-7");
        assertThat(plan.planName()).isEqualTo("第七批");
        assertThat(plan.batchNo()).isEqualTo("B-7");
        assertThat(plan.status()).isEqualTo(PlanStatus.APPROVED);
        assertThat(plan.planVersion()).isEqualTo(3L);
        assertThat(plan.remark()).isEqualTo("备注");
        assertThat(plan.cutoverWindow().start()).isNotNull();
    }

    @Test
    @DisplayName("不存在返回 empty；null 主键不查库")
    void notFound() {
        assertThat(repo.findById(9999L)).isEmpty();
        assertThat(repo.findById(null)).isEmpty();
    }
}
