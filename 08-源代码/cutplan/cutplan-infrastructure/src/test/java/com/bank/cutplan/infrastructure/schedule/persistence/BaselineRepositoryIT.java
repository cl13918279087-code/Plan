package com.bank.cutplan.infrastructure.schedule.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.schedule.domain.model.Baseline;
import com.bank.cutplan.schedule.domain.repository.BaselineRepository;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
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
 * 基线仓储集成测试（T-S4-06），跑真实 PostgreSQL。
 *
 * <p>要验三件只有真库才能确认的事：
 * jsonb 快照能原样存取、同一计划只有一条 ACTIVE 基线（唯一索引 + 条件更新）、
 * 撤销用 {@code status='ACTIVE'} 条件更新时第二次会返回 0 行。
 */
class BaselineRepositoryIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();
    private static final long PLAN_ID = 1024L;

    private static SqlSessionFactory factory;

    private SqlSession session;
    private BaselineRepository repo;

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
        try (InputStream in = BaselineRepositoryIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        cfg.addMapper(BaselineMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DELETE FROM sch_baseline");
            // 先清 task：plan 被 task 外键引用，反过来删会报外键冲突
            st.execute("TRUNCATE task CASCADE");
            st.execute("DELETE FROM plan_calendar");
            st.execute("DELETE FROM plan_member");
            st.execute("DELETE FROM plan");
            st.execute("INSERT INTO plan (id, plan_code, plan_name, batch_no,"
                + " cutover_start, cutover_finish, calendar_id, status, created_by, updated_by)"
                + " VALUES (" + PLAN_ID + ", 'P-BL', '基线测试计划', 'B-1',"
                + " '2026-12-13T00:00:00Z', '2026-12-14T00:00:00Z', 1, 'DRAFT', 0, 0)");
        }
        session = factory.openSession(true);
        repo = new MyBatisBaselineRepository(session.getMapper(BaselineMapper.class));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    @DisplayName("插入后主键回填，jsonb 快照原样取回")
    void insertAndReadBack() {
        Baseline inserted = repo.insert(Baseline.publish(PLAN_ID, 1,
            "{\"tasks\":[{\"taskPk\":1}]}", 1, 1001L, Instant.parse("2026-12-14T02:00:00Z")));

        assertThat(inserted.id()).isNotNull();
        Optional<Baseline> active = repo.findActive(PLAN_ID);
        assertThat(active).isPresent();
        // jsonb 存取后会被 PG 重新排版（多空格），所以比内容不比字面量
        assertThat(active.get().snapshot()).contains("taskPk").contains("1");
        assertThat(active.get().taskCount()).isEqualTo(1);
        assertThat(active.get().isActive()).isTrue();
    }

    @Test
    @DisplayName("序号按计划内自增")
    void nextBaselineNoIncrements() {
        assertThat(repo.nextBaselineNo(PLAN_ID)).isEqualTo(1);
        repo.insert(Baseline.publish(PLAN_ID, 1, "{}", 1, 1001L, Instant.now()));
        assertThat(repo.nextBaselineNo(PLAN_ID)).isEqualTo(2);
    }

    @Test
    @DisplayName("撤销只生效一次：第二次受影响行数为 0")
    void revokeIsIdempotentlyRejected() {
        Baseline inserted = repo.insert(Baseline.publish(PLAN_ID, 1, "{}", 1, 1001L,
            Instant.now()));

        int first = repo.revoke(inserted.id(), 1002L, Instant.now(), "需求变更");
        int second = repo.revoke(inserted.id(), 1003L, Instant.now(), "再撤一次");

        assertThat(first).isEqualTo(1);
        assertThat(second).isZero();
        assertThat(repo.findActive(PLAN_ID)).isEmpty();
    }

    @Test
    @DisplayName("列表按序号倒序，含已撤销")
    void listReturnsAllBaselines() {
        Baseline first = repo.insert(Baseline.publish(PLAN_ID, 1, "{}", 1, 1001L, Instant.now()));
        // 库里有 uk_baseline_active 唯一索引：同一计划不允许两条 ACTIVE，
        // 所以第二条必须先把第一条撤销
        repo.revoke(first.id(), 1002L, Instant.now(), "需求变更");
        repo.insert(Baseline.publish(PLAN_ID, 2, "{}", 1, 1001L, Instant.now()));

        List<Baseline> all = repo.listByPlan(PLAN_ID);

        assertThat(all).hasSize(2);
        assertThat(all.get(0).baselineNo()).isEqualTo(2);
    }

    @Test
    @DisplayName("同一计划第二条 ACTIVE 基线被唯一索引拦下")
    void secondActiveBaselineRejectedByUniqueIndex() {
        repo.insert(Baseline.publish(PLAN_ID, 1, "{}", 1, 1001L, Instant.now()));

        assertThatThrownBy(() -> repo.insert(Baseline.publish(PLAN_ID, 2, "{}", 1, 1001L,
            Instant.now())))
            .isInstanceOf(org.apache.ibatis.exceptions.PersistenceException.class);
    }
}
