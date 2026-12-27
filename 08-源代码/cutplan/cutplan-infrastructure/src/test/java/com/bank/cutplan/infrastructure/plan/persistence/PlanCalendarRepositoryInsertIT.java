package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.WorkPeriod;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalTime;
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
 * 日历创建端口的真库集成测试（S-20b3b1，跑真实 PostgreSQL）。
 *
 * <p>套用模板实例化时，模板的默认日历要在新计划下重建并拿到主键——
 * 计划行的 {@code calendar_id} 就指向它。这里钉三件事：
 * <ol>
 *   <li>插入后主键回填，且 {@code work_week}（数组）、{@code work_periods}（jsonb）、
 *       {@code holidays}（date[]）三类非标量列读回来与写入一致；</li>
 *   <li>同一计划可挂多本日历，{@code findByPlan} 按 id 升序全返，不互相覆盖；</li>
 *   <li>计划不存在时外键拦下，不会留下孤儿日历（那本日历谁也读不到）。</li>
 * </ol>
 *
 * <p>注：裸 {@code SqlSessionFactory} 不翻译 Spring 异常，外键冲突抛的是 MyBatis 的
 * {@code PersistenceException}，断言只验「炸了且原因是外键」。
 */
class PlanCalendarRepositoryInsertIT {

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MyBatisPlanCalendarRepository repo;

    @BeforeAll
    static void initSchema() {
        PostgresTestSupport.migrate();
        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver",
            PostgresTestSupport.url(), PostgresTestSupport.username(),
            PostgresTestSupport.password());
        Configuration cfg = new Configuration(
            new Environment("it", new JdbcTransactionFactory(), ds));
        cfg.setMapUnderscoreToCamelCase(true);
        cfg.addMapper(PlanCalendarMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        exec("TRUNCATE TABLE plan RESTART IDENTITY CASCADE");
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
    @DisplayName("插入后主键回填，三类非标量列读回一致")
    void insertBackfillsIdAndReadsBack() throws Exception {
        long planId = insertPlan("P-CAL-01");
        PlanCalendar calendar = PlanCalendar.create(planId, "工作日历", 480,
            List.of(1, 2, 3, 4, 5),
            List.of(new WorkPeriod(LocalTime.of(9, 0), LocalTime.of(12, 0)),
                new WorkPeriod(LocalTime.of(13, 0), LocalTime.of(18, 0))),
            List.of(LocalDate.of(2027, 1, 1)));

        long id = repo.insert(calendar, 1001L);

        assertThat(id).isPositive();
        // 不回填身份的话，计划行 calendar_id 只能填 null 或瞎猜
        assertThat(calendar.id()).isEqualTo(id);
        PlanCalendar saved = repo.findById(id).orElseThrow();
        assertThat(saved.planId()).isEqualTo(planId);
        assertThat(saved.calName()).isEqualTo("工作日历");
        assertThat(saved.dayMinutes()).isEqualTo(480);
        assertThat(saved.workWeek()).containsExactly(1, 2, 3, 4, 5);
        assertThat(saved.workPeriods()).containsExactly(
            new WorkPeriod(LocalTime.of(9, 0), LocalTime.of(12, 0)),
            new WorkPeriod(LocalTime.of(13, 0), LocalTime.of(18, 0)));
        assertThat(saved.holidays()).containsExactly(LocalDate.of(2027, 1, 1));
    }

    @Test
    @DisplayName("同一计划可挂多本日历：按 id 升序全返，新日历不覆盖旧日历")
    void multipleCalendarsUnderOnePlan() throws Exception {
        long planId = insertPlan("P-CAL-02");
        long first = repo.insert(PlanCalendar.continuous(planId, "默认 7×24"), 1001L);
        long second = repo.insert(PlanCalendar.create(planId, "5×8", 480,
            List.of(1, 2, 3, 4, 5),
            List.of(new WorkPeriod(LocalTime.of(9, 0), LocalTime.of(18, 0))),
            List.of()), 1001L);

        assertThat(second).isNotEqualTo(first);
        List<PlanCalendar> calendars = repo.findByPlan(planId);
        assertThat(calendars).extracting(PlanCalendar::id).containsExactly(first, second);
        assertThat(calendars).extracting(PlanCalendar::calName)
            .containsExactly("默认 7×24", "5×8");
        // 空缺省：模板骨架里没写工作时段时，holidays 必须是空数组而不是 null
        assertThat(calendars.get(1).holidays()).isEmpty();
    }

    @Test
    @DisplayName("计划不存在时外键拦下，不留孤儿日历")
    void unknownPlanIsRejected() {
        PlanCalendar orphan = PlanCalendar.continuous(999_999L, "孤儿日历");

        Throwable thrown = catchThrowable(() -> repo.insert(orphan, 1001L));

        assertThat(thrown).isNotNull();
        assertThat(rootMessage(thrown)).contains("fk");
        assertThat(orphan.id()).isNull();
    }

    private static String rootMessage(Throwable thrown) {
        Throwable cur = thrown;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return String.valueOf(cur.getMessage());
    }

    private static long insertPlan(String code) throws Exception {
        exec("INSERT INTO plan (plan_code, plan_name, batch_no, cutover_start, cutover_finish,"
            + " calendar_id, created_by, updated_by) VALUES ('" + code + "', '实例化目标',"
            + " 'B-8', '2027-01-10T00:00:00Z', '2027-01-11T00:00:00Z', 1, 1001, 1001)");
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                 "SELECT id FROM plan WHERE plan_code = '" + code + "'")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static void exec(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }
}
