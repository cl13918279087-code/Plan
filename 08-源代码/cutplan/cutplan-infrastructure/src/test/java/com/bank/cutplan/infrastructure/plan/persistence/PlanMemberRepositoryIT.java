package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import com.bank.cutplan.plan.domain.PlanMember;
import com.bank.cutplan.plan.domain.PlanRole;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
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
 * 成员列表仓储集成测试（S-20b2b），跑真实 PostgreSQL。
 *
 * <p>只有真库验得出：{@code data_scope} 为 NULL 与空串的往返、按 userId 升序、
 * 不同计划互不串行（漏 WHERE plan_id 会让模板把别的计划的人带走）。
 */
class PlanMemberRepositoryIT {

    private static final String URL = PostgresTestSupport.url();
    private static final String USER = PostgresTestSupport.username();
    private static final String PASSWORD = PostgresTestSupport.password();
    private static final long PLAN_A = 9401L;
    private static final long PLAN_B = 9402L;

    private static SqlSessionFactory factory;

    private SqlSession session;
    private PlanMemberRepository repo;

    @BeforeAll
    static void initFactory() {
        Flyway.configure()
            .dataSource(URL, USER, PASSWORD)
            .locations("classpath:db/migration")
            .baselineOnMigrate(true)
            .load()
            .migrate();

        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver", URL, USER, PASSWORD);
        Configuration cfg = new Configuration(
            new Environment("test", new JdbcTransactionFactory(), ds));
        cfg.addMapper(PlanMemberMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        cleanup();
        exec(plan(PLAN_A, "MB-A-" + PLAN_A));
        exec(plan(PLAN_B, "MB-B-" + PLAN_B));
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

    private static void cleanup() throws Exception {
        exec("DELETE FROM plan_member WHERE plan_id IN (" + PLAN_A + "," + PLAN_B + ")");
        exec("DELETE FROM plan WHERE id IN (" + PLAN_A + "," + PLAN_B + ")");
    }

    private static void exec(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    private static String plan(long id, String code) {
        return "INSERT INTO plan (id, plan_code, plan_name, batch_no, cutover_start,"
            + " cutover_finish, calendar_id, status, plan_version, created_by, updated_by)"
            + " VALUES (" + id + ", '" + code + "', '成员测试', 'B-" + id + "',"
            + " '2026-12-27T00:00:00Z', '2026-12-27T12:00:00Z', 1, 'DRAFT', 0, 0, 0)";
    }

    private static String member(long planId, long userId, String role, String scope) {
        return "INSERT INTO plan_member (plan_id, user_id, role, data_scope, created_by)"
            + " VALUES (" + planId + ", " + userId + ", '" + role + "',"
            + (scope == null ? " NULL" : " '" + scope + "'") + ", 0)";
    }

    @Test
    @DisplayName("按 userId 升序列出本计划成员，dataScope 为空与有值都原样取回，别计划不串入")
    void listsMembersOfPlanOrderedByUserId() throws Exception {
        exec(member(PLAN_A, 30L, "VIEWER", null));
        exec(member(PLAN_A, 10L, "OWNER", "S1,S2"));
        exec(member(PLAN_A, 20L, "AUDITOR", ""));
        exec(member(PLAN_B, 5L, "EDITOR", null));

        List<PlanMember> list = repo.listByPlan(PLAN_A);

        assertThat(list).extracting(PlanMember::userId).containsExactly(10L, 20L, 30L);
        assertThat(list).extracting(PlanMember::role)
            .containsExactly(PlanRole.OWNER, PlanRole.AUDITOR, PlanRole.VIEWER);
        assertThat(list).extracting(PlanMember::dataScope).containsExactly("S1,S2", "", null);
        assertThat(list).allSatisfy(m -> {
            assertThat(m.id()).isNotNull();
            assertThat(m.planId()).isEqualTo(PLAN_A);
        });
    }

    @Test
    @DisplayName("无成员的计划返回空表（不返回 null）")
    void emptyPlanGivesEmptyList() {
        assertThat(repo.listByPlan(PLAN_A)).isEmpty();
    }

    @Test
    @DisplayName("库里出现认不出的角色 → 跳过该行（与 findRole 同口径：未知角色=无权限）")
    void unknownRoleRowIsSkipped() {
        PlanMemberMapper.MemberRow ok = new PlanMemberMapper.MemberRow();
        ok.id = 1L;
        ok.planId = PLAN_A;
        ok.userId = 11L;
        ok.role = "EDITOR";
        PlanMemberMapper.MemberRow dirty = new PlanMemberMapper.MemberRow();
        dirty.id = 2L;
        dirty.planId = PLAN_A;
        dirty.userId = 12L;
        dirty.role = "TEMP_EDITOR";
        PlanMemberMapper fake = new PlanMemberMapper() {
            @Override
            public String findRole(long planId, long userId) {
                return null;
            }

            @Override
            public List<MemberRow> listByPlan(long planId) {
                return List.of(ok, dirty);
            }

            @Override
            public int insert(MemberInsertRow row, long operatorId) {
                throw new UnsupportedOperationException("列表测试不写库");
            }
        };

        List<PlanMember> list = new MyBatisPlanMemberRepository(fake).listByPlan(PLAN_A);

        assertThat(list).extracting(PlanMember::userId).containsExactly(11L);
    }
}
