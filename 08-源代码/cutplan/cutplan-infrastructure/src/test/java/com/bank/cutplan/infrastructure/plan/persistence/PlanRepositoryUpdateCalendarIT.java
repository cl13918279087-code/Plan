package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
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
 * 计划默认日历回写端口的真库集成测试（S-20b3b2a）。
 *
 * <p>套用模板实例化的落库顺序被 {@code plan.calendar_id} NOT NULL 与
 * {@code plan_calendar.plan_id} 外键互为前置卡住，只能「插 plan 占位 → 插日历 → 回写」。
 * 回写这一步的失败方式是<b>静默</b>的：update 条件写错（漏了 deleted_at 过滤、
 * 改错了 version）表面都返回成功。这里钉三件事：
 * <ol>
 *   <li>回写后读回来 calendar_id 是新值，且 plan_version 不被推动（日历挂接不改依赖图）；</li>
 *   <li>已软删计划回写返回 0（不能被当成「已回写」）；</li>
 *   <li>calendarId 为空必须在 SQL 之前炸（列 NOT NULL，落库只会变成 500）。</li>
 * </ol>
 */
class PlanRepositoryUpdateCalendarIT {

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
    @DisplayName("占位 0 插入后回写真实日历：读回新日历，plan_version 不被推动")
    void updateCalendarIdWritesBackAndKeepsVersion() {
        long id = repo.insert(newPlan("P-WB-01", 0L), 1001L);

        int affected = repo.updateCalendarId(id, 88L, 2002L);

        assertThat(affected).isEqualTo(1);
        Plan saved = repo.findById(id).orElseThrow();
        assertThat(saved.calendarId()).isEqualTo(88L);
        assertThat(saved.planVersion()).isZero();
        assertThat(saved.status().name()).isEqualTo("DRAFT");
    }

    @Test
    @DisplayName("已软删计划回写返回 0：不能把「没更新到」当成功")
    void softDeletedPlanIsNotUpdated() throws Exception {
        long id = repo.insert(newPlan("P-WB-DEL", 0L), 1001L);
        exec("UPDATE plan SET deleted_at = now() WHERE id = " + id);

        assertThat(repo.updateCalendarId(id, 88L, 2002L)).isZero();
    }

    @Test
    @DisplayName("不存在的计划返回 0；calendarId 为空在拼 SQL 之前就炸")
    void missingPlanReturnsZeroAndNullCalendarRejected() {
        assertThat(repo.updateCalendarId(999_999L, 88L, 2002L)).isZero();
        assertThat(repo.updateCalendarId(null, 88L, 2002L)).isZero();

        long id = repo.insert(newPlan("P-WB-NULL", 0L), 1001L);
        Throwable thrown = catchThrowable(() -> repo.updateCalendarId(id, null, 2002L));
        assertThat(thrown).isInstanceOf(NullPointerException.class);
    }

    private static Plan newPlan(String code, Long calendarId) {
        return Plan.create(code, "套用模板生成", "B-8",
            TimeRange.of(Instant.parse("2027-01-10T00:00:00Z"),
                Instant.parse("2027-01-11T00:00:00Z")), calendarId);
    }

    private static void exec(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }
}
