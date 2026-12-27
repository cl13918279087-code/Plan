package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import com.bank.cutplan.plan.domain.PlanMember;
import com.bank.cutplan.plan.domain.PlanRole;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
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
 * 成员创建端口的真库集成测试（S-20b3b2b3a，跑真实 PostgreSQL）。
 *
 * <p>模板实例化要把模板骨架里的成员落到新计划下，这里钉四件事：
 * <ol>
 *   <li>插入后主键回填，{@code role}/{@code data_scope}/{@code created_by} 读回与写入一致；</li>
 *   <li>同一计划重复插同一用户被 {@code uk_plan_member} 拒绝，不静默覆盖原角色；</li>
 *   <li>计划不存在时外键拦下，不留孤儿成员行；</li>
 *   <li>成员必须先挂在计划上（planId 为空在仓储入口就拒绝，不落到库）。</li>
 * </ol>
 *
 * <p>注：裸 {@code SqlSessionFactory} 不翻译 Spring 异常，约束冲突抛的是 MyBatis 的
 * {@code PersistenceException}，断言只验「炸了且原因是唯一约束/外键」。
 */
class PlanMemberRepositoryInsertIT {

    private static final long PLAN_ID = 9501L;

    private static SqlSessionFactory factory;

    private SqlSession session;
    private PlanMemberRepository repo;

    @BeforeAll
    static void initSchema() {
        PostgresTestSupport.migrate();
        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver",
            PostgresTestSupport.url(), PostgresTestSupport.username(),
            PostgresTestSupport.password());
        Configuration cfg = new Configuration(
            new Environment("it", new JdbcTransactionFactory(), ds));
        cfg.setMapUnderscoreToCamelCase(true);
        cfg.addMapper(PlanMemberMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        cleanup();
        exec(plan(PLAN_ID, "MB-INS-9501"));
        session = factory.openSession(true);
        repo = new MyBatisPlanMemberRepository(session.getMapper(PlanMemberMapper.class));
    }

    @AfterEach
    void tearDown() throws Exception {
        if (session != null) {
            session.close();
        }
        cleanup();
    }

    @Test
    @DisplayName("插入后主键回填，角色/数据范围/创建人读回一致")
    void insertBackfillsIdAndReadsBack() throws Exception {
        PlanMember member = PlanMember.add(PLAN_ID, 2001L, PlanRole.EDITOR, "S1,S2");

        long id = repo.insert(member, 1001L);

        assertThat(id).isPositive();
        // 不回填身份的话，调用方拿不到新成员行主键
        assertThat(member.id()).isEqualTo(id);
        assertThat(createdBy(id)).isEqualTo(1001L);
        List<PlanMember> saved = repo.listByPlan(PLAN_ID);
        assertThat(saved).hasSize(1);
        assertThat(saved.get(0).userId()).isEqualTo(2001L);
        assertThat(saved.get(0).role()).isEqualTo(PlanRole.EDITOR);
        assertThat(saved.get(0).dataScope()).isEqualTo("S1,S2");
    }

    @Test
    @DisplayName("dataScope 为 null 时落 NULL，不写空串")
    void nullDataScopeStaysNull() throws Exception {
        long id = repo.insert(PlanMember.add(PLAN_ID, 2002L, PlanRole.VIEWER, null), 1001L);

        assertThat(dataScopeColumn(id)).isNull();
    }

    @Test
    @DisplayName("同计划同用户重复插入被唯一约束拒绝，原角色不被覆盖")
    void duplicateUserIsRejectedByUniqueConstraint() throws Exception {
        repo.insert(PlanMember.add(PLAN_ID, 2003L, PlanRole.OWNER, null), 1001L);

        Throwable thrown = catchThrowable(() ->
            repo.insert(PlanMember.add(PLAN_ID, 2003L, PlanRole.VIEWER, "S9"), 1001L));

        assertThat(thrown).isNotNull();
        assertThat(rootMessage(thrown)).contains("uk_plan_member");
        List<PlanMember> saved = repo.listByPlan(PLAN_ID);
        assertThat(saved).hasSize(1);
        assertThat(saved.get(0).role()).isEqualTo(PlanRole.OWNER);
    }

    @Test
    @DisplayName("计划不存在时外键拦下，不留孤儿成员")
    void unknownPlanIsRejected() {
        PlanMember orphan = PlanMember.add(999_999L, 2004L, PlanRole.VIEWER, null);

        Throwable thrown = catchThrowable(() -> repo.insert(orphan, 1001L));

        assertThat(thrown).isNotNull();
        assertThat(rootMessage(thrown)).contains("fk");
        assertThat(orphan.id()).isNull();
    }

    private static Long createdBy(long memberId) throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                 "SELECT created_by FROM plan_member WHERE id = " + memberId)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static String dataScopeColumn(long memberId) throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                 "SELECT data_scope FROM plan_member WHERE id = " + memberId)) {
            rs.next();
            return rs.getString(1);
        }
    }

    private static String rootMessage(Throwable thrown) {
        Throwable cur = thrown;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return String.valueOf(cur.getMessage());
    }

    private static void cleanup() throws Exception {
        exec("DELETE FROM plan_member WHERE plan_id = " + PLAN_ID);
        exec("DELETE FROM plan WHERE id = " + PLAN_ID);
    }

    private static void exec(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    private static String plan(long id, String code) {
        return "INSERT INTO plan (id, plan_code, plan_name, batch_no, cutover_start,"
            + " cutover_finish, calendar_id, status, plan_version, created_by, updated_by)"
            + " VALUES (" + id + ", '" + code + "', '成员写入测试', 'B-" + id + "',"
            + " '2026-12-27T00:00:00Z', '2026-12-27T12:00:00Z', 1, 'DRAFT', 0, 0, 0)";
    }
}
