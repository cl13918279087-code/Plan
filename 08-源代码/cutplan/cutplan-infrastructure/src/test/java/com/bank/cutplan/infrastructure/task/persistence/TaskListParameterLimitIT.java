package com.bank.cutplan.infrastructure.task.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.application.task.TaskQueryService;
import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanRepository;
import com.bank.cutplan.infrastructure.plan.persistence.PlanMapper;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 守住「计划级列表不得把行数变成绑定参数」这条实现约束（T-S5-06 缺陷回归）。
 *
 * <p>缺陷原貌：{@code findParentIdsWithChildren} 把整棵计划的全部 task id 当 {@code IN (...)}
 * 绑定参数传进去，10 万行的计划即 10 万个参数，PostgreSQL 单个 PreparedStatement
 * 上限 65535 → {@code GET /plans/2/tasks} 直接 500 {@code E10005}。
 *
 * <p>为什么用真库而不是 mock：上限是驱动/数据库侧的硬限制，mock 仓储永远通过，
 * 测不到这件事。这里造 7 万行（刚过 65535），一旦有人把 id 列表重新塞回参数里，
 * 这条用例立刻抛 {@code PSQLException: PreparedStatement can have at most 65,535 parameters}。
 */
class TaskListParameterLimitIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();

    /** 65535 是 PG 的单语句绑定参数上限，取 70000 确保越界。 */
    private static final int WIDE_ROWS = 70_000;

    private static SqlSessionFactory factory;

    private SqlSession session;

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
        parse(cfg, "mapper/TaskMapper.xml");
        cfg.addMapper(PlanMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    private static void parse(Configuration cfg, String resource) {
        try (InputStream in = TaskListParameterLimitIT.class.getClassLoader()
            .getResourceAsStream(resource)) {
            new XMLMapperBuilder(in, cfg, resource, cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException(resource + " 加载失败", e);
        }
    }

    @AfterEach
    void closeSession() {
        // 必须显式关：openSession() 不在 autocommit 下，留着就是 idle in transaction，
        // 会把后面的 TRUNCATE 卡死（第一次跑就死在这里）。
        if (session != null) {
            session.close();
            session = null;
        }
    }

    @AfterAll
    static void cleanUp() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("TRUNCATE task CASCADE");
            st.execute("DELETE FROM plan_calendar");
            st.execute("DELETE FROM plan_member");
            st.execute("DELETE FROM plan");
        }
    }

    @Test
    @DisplayName("7 万行计划的全量列表能取出来，不会撞 65535 绑定参数上限")
    void widePlanListDoesNotHitParameterLimit() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("TRUNCATE task CASCADE");
            st.execute("DELETE FROM plan_calendar");
            st.execute("DELETE FROM plan_member");
            st.execute("DELETE FROM plan");
            st.execute("INSERT INTO plan (id, plan_code, plan_name, batch_no,"
                + " cutover_start, cutover_finish, calendar_id, status, created_by, updated_by)"
                + " VALUES (1, 'P-WIDE', '宽表计划', 'B-1',"
                + " '2026-12-13T00:00:00Z', '2026-12-14T00:00:00Z', 1, 'DRAFT', 0, 0)");
            // 1 条根 + 7 万个子：一次 SQL 灌进去，逐条 insert 会慢到不可接受
            st.execute("INSERT INTO task (id, task_id, plan_id, parent_id, wbs_code, sort_no,"
                + " level, name, created_by, updated_by)"
                + " VALUES (1, '900001', 1, NULL, '1', 1, 1, '根', 0, 0)");
            st.execute("INSERT INTO task (id, task_id, plan_id, parent_id, wbs_code, sort_no,"
                + " level, name, created_by, updated_by)"
                + " SELECT 100000 + i, lpad((100000 + i)::text, 6, '0'), 1, 1,"
                + " '1.' || i, i, 2, '子任务' || i, 0, 0"
                + " FROM generate_series(1, " + WIDE_ROWS + ") AS i");
        }

        session = factory.openSession();
        TaskQueryService queryService = new TaskQueryService(
            new MyBatisTaskRepository(session.getMapper(TaskMapper.class)),
            new MyBatisPlanRepository(session.getMapper(PlanMapper.class)));

        TaskQueryService.TaskList list = queryService.list(1L);

        assertThat(list.items()).hasSize(WIDE_ROWS + 1);
        // hasChildren 由父节点集合算出：根节点必须被标出来，否则前端不显示展开箭头
        assertThat(list.items()).filteredOn(n -> n.taskPk() == 1L)
            .singleElement()
            .matches(TaskQueryService.TaskNode::hasChildren);
    }
}
