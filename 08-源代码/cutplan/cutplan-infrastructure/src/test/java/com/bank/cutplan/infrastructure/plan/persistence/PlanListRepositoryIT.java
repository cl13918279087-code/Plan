package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import com.bank.cutplan.plan.domain.repository.PlanListRepository.PlanSummary;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 计划列表读模型集成测试（D-13），跑真实 PostgreSQL（Testcontainers）。
 *
 * <p>这个查询是**首页第一屏**，三条性质必须是真的而不是看起来的：
 * <ol>
 *   <li>只返回「我是成员」的计划——成员过滤写在 SQL 里，先查全表再在内存里筛，
 *       等于把不该看的计划先读进了 JVM（日志、堆转储都会带出去）；</li>
 *   <li>已软删的计划不出现，<b>但分页总数与列表同口径</b>，否则前端会显示「第 2 页是空的」；</li>
 *   <li>按割接窗口倒序：最近要做的排最前。</li>
 * </ol>
 */
class PlanListRepositoryIT {

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MyBatisPlanListRepository repo;

    @BeforeAll
    static void initSchema() {
        PostgresTestSupport.migrate();
        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver",
            PostgresTestSupport.url(), PostgresTestSupport.username(),
            PostgresTestSupport.password());
        Configuration cfg = new Configuration(
            new Environment("it", new JdbcTransactionFactory(), ds));
        // 与 bootstrap 的 application.yml 一致：Row 的 public 字段靠它把 plan_code 映到 planCode
        cfg.setMapUnderscoreToCamelCase(true);
        cfg.addMapper(PlanListMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement()) {
            st.execute("TRUNCATE TABLE plan_member RESTART IDENTITY CASCADE");
            st.execute("TRUNCATE TABLE task RESTART IDENTITY CASCADE");
            st.execute("TRUNCATE TABLE plan RESTART IDENTITY CASCADE");
            // 三个计划：早期/中期/晚期，外加一个已软删的
            st.execute(plan(1, "P-1", "第一批", "2026-12-20T00:00:00Z", null));
            st.execute(plan(2, "P-2", "第二批", "2026-12-22T00:00:00Z", null));
            st.execute(plan(3, "P-3", "第三批", "2026-12-24T00:00:00Z", null));
            st.execute(plan(4, "P-4", "已删计划", "2026-12-26T00:00:00Z", "2026-12-23T00:00:00Z"));
            // 用户 1001 参与 1/2/3/4；用户 2002 只参与 1
            st.execute(member(1, 1001, "OWNER"));
            st.execute(member(2, 1001, "EDITOR"));
            st.execute(member(3, 1001, "VIEWER"));
            st.execute(member(4, 1001, "AUDITOR"));
            st.execute(member(1, 2002, "EDITOR"));
        }
        session = factory.openSession(true);
        repo = new MyBatisPlanListRepository(session.getMapper(PlanListMapper.class));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    private static String plan(long id, String code, String name, String start, String deletedAt) {
        return "INSERT INTO plan (id, plan_code, plan_name, batch_no, cutover_start,"
            + " cutover_finish, calendar_id, status, plan_version, created_by, updated_by, deleted_at)"
            + " VALUES (" + id + ", '" + code + "', '" + name + "', 'B-" + id + "', '"
            + start + "', '" + start.replace("00:00:00", "12:00:00") + "', 1, 'DRAFT', 0, 0, 0,"
            + (deletedAt == null ? " NULL)" : " '" + deletedAt + "')");
    }

    private static String member(long planId, long userId, String role) {
        return "INSERT INTO plan_member (plan_id, user_id, role, created_by)"
            + " VALUES (" + planId + ", " + userId + ", '" + role + "', 0)";
    }

    @Test
    @DisplayName("只返回我是成员的计划，按割接窗口倒序（最近要做的排最前）")
    void listsOwnPlansNewestFirst() {
        List<PlanSummary> page = repo.findByMember(1001L, 0, 10);

        // 4 号已软删，不出现；顺序按 cutover_start 倒序
        assertThat(page).extracting(PlanSummary::planCode).containsExactly("P-3", "P-2", "P-1");
        assertThat(page.get(0).role()).isEqualTo("VIEWER");
    }

    @Test
    @DisplayName("成员过滤：别人的计划一条都不出现（安全要求，不是体验问题）")
    void filtersByMember() {
        assertThat(repo.findByMember(2002L, 0, 10))
            .extracting(PlanSummary::planCode).containsExactly("P-1");
        assertThat(repo.findByMember(9999L, 0, 10)).isEmpty();
    }

    @Test
    @DisplayName("分页：offset/limit 生效，总数与列表同口径（不含软删，否则前端会显示空页）")
    void paginatesConsistently() {
        assertThat(repo.findByMember(1001L, 0, 2)).extracting(PlanSummary::planCode)
            .containsExactly("P-3", "P-2");
        assertThat(repo.findByMember(1001L, 2, 2)).extracting(PlanSummary::planCode)
            .containsExactly("P-1");
        assertThat(repo.countByMember(1001L)).isEqualTo(3);
        // 越界页返回空而不是报错
        assertThat(repo.findByMember(1001L, 99, 10)).isEmpty();
    }

    @Test
    @DisplayName("非法参数返回空页/0，不抛异常：只读列表没有「非法请求」可言")
    void invalidArgumentsReturnEmpty() {
        assertThat(repo.findByMember(0L, 0, 10)).isEmpty();
        assertThat(repo.findByMember(-1L, 0, 10)).isEmpty();
        assertThat(repo.findByMember(1001L, -1, 10)).isEmpty();
        assertThat(repo.findByMember(1001L, 0, 0)).isEmpty();
        assertThat(repo.countByMember(0L)).isZero();
    }

    @Test
    @DisplayName("字段映射完整：时间戳转 Instant 不为空，role 原样带出给前端判按钮")
    void mapsAllFields() {
        PlanSummary summary = repo.findByMember(2002L, 0, 1).get(0);

        assertThat(summary.planCode()).isEqualTo("P-1");
        assertThat(summary.planName()).isEqualTo("第一批");
        assertThat(summary.batchNo()).isEqualTo("B-1");
        assertThat(summary.cutoverStart()).isNotNull();
        assertThat(summary.cutoverFinish()).isNotNull();
        assertThat(summary.status()).isEqualTo("DRAFT");
        assertThat(summary.role()).isEqualTo("EDITOR");
    }
}