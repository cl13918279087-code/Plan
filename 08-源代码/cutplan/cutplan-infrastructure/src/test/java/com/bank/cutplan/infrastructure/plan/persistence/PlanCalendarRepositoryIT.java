package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.WorkPeriod;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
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
 * 计划日历仓储集成测试（T-S2-09），跑真实 PostgreSQL。
 *
 * <p>要验的是三件只有真库才能确认的事：{@code smallint[]} 与 {@code date[]}
 * 两个数组列能正确往返、{@code jsonb} 里的工作时段能解析成领域对象、
 * 节假日清单不丢日期。
 */
class PlanCalendarRepositoryIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MyBatisPlanCalendarRepository repo;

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
        try (InputStream in = PlanCalendarRepositoryIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        cfg.addMapper(PlanCalendarMapper.class);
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
                + " VALUES (1, 'P-CAL', '日历测试计划', 'B-1',"
                + " '2026-12-13T00:00:00Z', '2026-12-14T00:00:00Z', 1, 'DRAFT', 0, 0)");
        }
        session = factory.openSession(true);
        repo = new MyBatisPlanCalendarRepository(session.getMapper(PlanCalendarMapper.class));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    @DisplayName("写入并读回：工作日、工作时段、节假日三者都保真")
    void roundTripKeepsCalendar() throws Exception {
        insertCalendar();

        PlanCalendar loaded = repo.findById(100L).orElseThrow();

        assertThat(loaded.planId()).isEqualTo(1L);
        assertThat(loaded.calName()).isEqualTo("夜窗");
        assertThat(loaded.dayMinutes()).isEqualTo(360);
        assertThat(loaded.workWeek()).containsExactly(1, 2, 3, 4, 5);
        assertThat(loaded.holidays())
            .containsExactly(LocalDate.of(2026, 12, 28), LocalDate.of(2026, 12, 29));
        assertThat(loaded.workPeriods()).hasSize(2);
        assertThat(loaded.workPeriods().get(0).start()).isEqualTo(LocalTime.of(9, 0));
        assertThat(loaded.workPeriods().get(0).end()).isEqualTo(LocalTime.of(12, 0));
        assertThat(loaded.workPeriods().get(1).start()).isEqualTo(LocalTime.of(20, 0));
        assertThat(loaded.workPeriods().get(1).end()).isEqualTo(LocalTime.of(23, 0));
    }

    @Test
    @DisplayName("按计划取：该计划的全部日历，按 id 升序")
    void findByPlanReturnsAll() throws Exception {
        insertCalendar();
        insertSecondCalendar();

        List<PlanCalendar> calendars = repo.findByPlan(1L);

        assertThat(calendars).hasSize(2);
        assertThat(calendars.get(0).id()).isEqualTo(100L);
        assertThat(calendars.get(1).id()).isEqualTo(101L);
    }

    @Test
    @DisplayName("不存在的日历：返回空而不是抛错")
    void missingCalendarReturnsEmpty() {
        assertThat(repo.findById(999L)).isEmpty();
        assertThat(repo.findById(null)).isEmpty();
    }

    private void insertCalendar() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("INSERT INTO plan_calendar (id, plan_id, cal_name, day_minutes, work_week,"
                + " work_periods, holidays, created_by, updated_by) VALUES"
                + " (100, 1, '夜窗', 360, '{1,2,3,4,5}',"
                + " '[{\"start\":\"09:00:00\",\"end\":\"12:00:00\"},"
                + " {\"start\":\"20:00:00\",\"end\":\"23:00:00\"}]'::jsonb,"
                + " '{2026-12-28, 2026-12-29}', 0, 0)");
        }
    }

    private void insertSecondCalendar() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("INSERT INTO plan_calendar (id, plan_id, cal_name, day_minutes, work_week,"
                + " work_periods, holidays, created_by, updated_by) VALUES"
                + " (101, 1, '全天', 1440, '{1,2,3,4,5,6,7}',"
                + " '[{\"start\":\"00:00:00\",\"end\":\"23:59:00\"}]'::jsonb, '{}', 0, 0)");
        }
    }
}
