package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import com.bank.cutplan.plan.domain.Plan;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Optional;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 结构代次自增的集成测试（L-80 修复，跑真实 PostgreSQL）。
 *
 * <p>这条 SQL 是「拓扑序缓存能不能失效」的唯一支点。写成内存判断而不是库内自增，
 * 或写成「读出来算好再写回」，两个实例同时改依赖时会丢一次自增——缓存键没变，
 * 旧拓扑序继续被复用，算出来的日期与依赖矛盾却不报错。所以这里必须在真库上验：
 * <ol>
 *   <li>自增是在库里做的（连续两次调用得到 0→1→2，不是覆盖成同一个值）；</li>
 *   <li>已软删的计划返回 0（调用方据此报 E20002，而不是静默成功）；</li>
 *   <li>顺带确认读回来的聚合根带的是新版本，重算才会缓存未命中。</li>
 * </ol>
 */
class PlanRepositoryBumpIT {

    private static final long PLAN_ID = 7L;

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MyBatisPlanRepository repo;

    @BeforeAll
    static void initSchema() {
        PostgresTestSupport.migrate();
        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver",
            PostgresTestSupport.url(), PostgresTestSupport.username(),
            PostgresTestSupport.password());
        Configuration cfg = new Configuration(
            new Environment("it", new JdbcTransactionFactory(), ds));
        cfg.setMapUnderscoreToCamelCase(true);
        cfg.addMapper(PlanMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        exec("TRUNCATE TABLE plan RESTART IDENTITY CASCADE");
        exec("INSERT INTO plan (id, plan_code, plan_name, batch_no, cutover_start,"
            + " cutover_finish, calendar_id, status, plan_version, created_by, updated_by)"
            + " VALUES (" + PLAN_ID + ", 'P-7', '代次测试', 'B-7',"
            + " '2026-12-20T00:00:00Z', '2026-12-21T00:00:00Z', 1, 'DRAFT', 0, 0, 0)");
        session = factory.openSession(true);
        repo = new MyBatisPlanRepository(session.getMapper(PlanMapper.class));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    @DisplayName("连续推进两次得到 0→1→2：是库内自增，不是把同一个值反复写回")
    void bumpIncrementsInDatabase() {
        assertThat(repo.bumpVersion(PLAN_ID, 1001L)).isEqualTo(1);
        assertThat(repo.bumpVersion(PLAN_ID, 1001L)).isEqualTo(1);

        Plan plan = repo.findById(PLAN_ID).orElseThrow();
        assertThat(plan.planVersion()).isEqualTo(2L);
    }

    @Test
    @DisplayName("已软删的计划返回 0：调用方必须报 E20002，不能让缓存键停在旧值上假装成功")
    void bumpOnDeletedPlanReturnsZero() throws Exception {
        exec("UPDATE plan SET deleted_at = now() WHERE id = " + PLAN_ID);

        assertThat(repo.bumpVersion(PLAN_ID, 1001L)).isZero();
    }

    @Test
    @DisplayName("推进后读到的聚合根带新版本：重算才会缓存未命中（这是失效链路的本体）")
    void readReflectsBumpedVersion() {
        Optional<Plan> before = repo.findById(PLAN_ID);
        assertThat(before).isPresent();
        long old = before.get().planVersion();

        repo.bumpVersion(PLAN_ID, 1001L);

        assertThat(repo.findById(PLAN_ID).orElseThrow().planVersion()).isEqualTo(old + 1);
    }

    private static void exec(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }
}
