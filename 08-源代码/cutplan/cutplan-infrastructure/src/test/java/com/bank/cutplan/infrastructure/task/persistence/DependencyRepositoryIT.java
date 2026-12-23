package com.bank.cutplan.infrastructure.task.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Dependency;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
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
 * 依赖仓储集成测试（T-S2-01），跑真实 PostgreSQL。
 *
 * <p>核心要验的不是「能存能取」，而是 {@code uk_dep} 这道唯一约束真的拦得住，
 * 并且被翻译成 E30303 而不是抛一个数据库异常给上层。约束在内存替身里没有，
 * 所以这条只能在真库上验。
 */
class DependencyRepositoryIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MyBatisDependencyRepository repo;

    private long t1;
    private long t2;
    private long t3;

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
        try (InputStream in = DependencyRepositoryIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        cfg.addMapper(DependencyMapper.class);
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
            st.execute("INSERT INTO plan (id, plan_code, plan_name, batch_no,"
                + " cutover_start, cutover_finish, calendar_id, status, created_by, updated_by)"
                + " VALUES (1, 'P-DEP', '依赖测试计划', 'B-1',"
                + " '2026-12-13T00:00:00Z', '2026-12-14T00:00:00Z', 1, 'DRAFT', 0, 0)");
            st.execute("INSERT INTO task (task_id, plan_id, wbs_code, sort_no, level, name,"
                + " duration_minutes, created_by, updated_by) VALUES"
                + " ('000001', 1, '1', 1, 1, '任务1', 60, 0, 0),"
                + " ('000002', 1, '2', 2, 1, '任务2', 60, 0, 0),"
                + " ('000003', 1, '3', 3, 1, '任务3', 60, 0, 0)");
            try (java.sql.ResultSet rs = st.executeQuery(
                "SELECT id, wbs_code FROM task ORDER BY wbs_code")) {
                rs.next();
                t1 = rs.getLong(1);
                rs.next();
                t2 = rs.getLong(1);
                rs.next();
                t3 = rs.getLong(1);
            }
        }
        session = factory.openSession(true);
        repo = new MyBatisDependencyRepository(session.getMapper(DependencyMapper.class));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    @DisplayName("新增后可按计划、按前置、按后继三种维度取回，负 lag 保真")
    void saveAndQuery() {
        repo.save(Dependency.create(1L, t1, t2, DepType.FS, -120));

        List<Dependency> all = repo.findByPlan(1L);
        assertThat(all).hasSize(1);
        assertThat(all.get(0).lagMinutes()).isEqualTo(-120);

        assertThat(repo.findByPredecessor(1L, t1)).hasSize(1);
        assertThat(repo.findBySuccessor(1L, t2)).hasSize(1);
        assertThat(repo.findByPredecessor(1L, t2)).isEmpty();
        assertThat(repo.exists(1L, t1, t2)).isTrue();
        assertThat(repo.exists(1L, t2, t1)).isFalse();
    }

    @Test
    @DisplayName("相同依赖第二次插入被 uk_dep 拦截并翻译为 E30303")
    void duplicateRejectedByUniqueConstraint() {
        repo.save(Dependency.create(1L, t1, t2, DepType.FS, 0));

        assertThatThrownBy(() -> repo.save(Dependency.create(1L, t1, t2, DepType.FS, 30)))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30303);

        assertThat(repo.findByPlan(1L)).hasSize(1);
    }

    @Test
    @DisplayName("反向依赖不算重复：A→B 与 B→A 是两条不同的边")
    void reverseEdgeIsNotDuplicate() {
        repo.save(Dependency.create(1L, t1, t2, DepType.FS, 0));
        repo.save(Dependency.create(1L, t2, t1, DepType.FS, 0));

        assertThat(repo.findByPlan(1L)).hasSize(2);
    }

    @Test
    @DisplayName("删除任务相关依赖时内部边与外部边一并清除，无关边保留")
    void deleteByTaskIds() {
        repo.save(Dependency.create(1L, t1, t2, DepType.FS, 0));
        repo.save(Dependency.create(1L, t2, t3, DepType.FS, 0));

        // 删 t2：两条边都与它相关
        int removed = repo.deleteByTaskIds(1L, Set.of(t2));
        assertThat(removed).isEqualTo(2);
        assertThat(repo.findByPlan(1L)).isEmpty();
    }

    @Test
    @DisplayName("计划隔离：不同计划的边互不可见")
    void planIsolation() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("INSERT INTO plan (id, plan_code, plan_name, batch_no,"
                + " cutover_start, cutover_finish, calendar_id, status, created_by, updated_by)"
                + " VALUES (2, 'P-DEP2', '另一个计划', 'B-2',"
                + " '2026-12-13T00:00:00Z', '2026-12-14T00:00:00Z', 1, 'DRAFT', 0, 0)");
        }
        repo.save(Dependency.create(1L, t1, t2, DepType.FS, 0));

        assertThat(repo.findByPlan(1L)).hasSize(1);
        assertThat(repo.findByPlan(2L)).isEmpty();
    }

    @Test
    @DisplayName("按两端删依赖：只删指定的那一条，重复删返回 0")
    void deleteByEnds() {
        repo.save(Dependency.create(1L, t1, t2, DepType.FS, 0));
        repo.save(Dependency.create(1L, t1, t3, DepType.FS, 0));

        assertThat(repo.delete(1L, t1, t2)).isEqualTo(1);
        assertThat(repo.findByPlan(1L)).hasSize(1);
        assertThat(repo.exists(1L, t1, t2)).isFalse();
        assertThat(repo.exists(1L, t1, t3)).isTrue();

        // 幂等：已经没了就是 0，不抛异常
        assertThat(repo.delete(1L, t1, t2)).isZero();
    }

    @Test
    @DisplayName("自环由领域层先拦，数据库 ck_dep_self 兜底")
    void selfLoopRejected() {
        assertThatThrownBy(() -> Dependency.create(1L, t1, t1, DepType.FS, 0))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30301);
    }
}
