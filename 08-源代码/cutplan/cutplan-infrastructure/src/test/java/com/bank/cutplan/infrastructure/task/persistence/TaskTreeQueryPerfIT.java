package com.bank.cutplan.infrastructure.task.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.application.task.TaskQueryService;
import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanRepository;
import com.bank.cutplan.infrastructure.plan.persistence.PlanMapper;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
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
 * 任务树查询性能验证（T-S1-11，M2 门禁证据）。
 *
 * <p>验收指标：5000 任务规模下「3 层展开」P95 ≤ 400ms。
 *
 * <p>为什么这条要用真库跑而不是纯单测：树的耗时全在 SQL 上——
 * 索引是否命中、{@code hasChildren} 是否有 N+1、IN 查询是否退化成全表扫。
 * 用内存仓储测出来的 0.3ms 对这个指标毫无意义。
 *
 * <p>数据形态刻意造成「宽扇出」：50 个顶级 × 20 个子 × 4 个孙 = 5050 个任务，
 * 一层最多 50/20 个节点。这比一根 5000 长的链更接近真实割接计划，
 * 也更能暴露逐节点 count 的 N+1 问题。
 */
class TaskTreeQueryPerfIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();

    private static final int TOPS = 50;
    private static final int CHILDREN = 20;
    private static final int GRANDCHILDREN = 4;
    private static final int ROUNDS = 30;
    private static final long P95_BUDGET_MS = 400L;

    private static SqlSessionFactory factory;

    private SqlSession session;
    private TaskQueryService queryService;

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
        try (InputStream in = TaskTreeQueryPerfIT.class.getClassLoader()
            .getResourceAsStream(resource)) {
            new XMLMapperBuilder(in, cfg, resource, cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException(resource + " 加载失败", e);
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD)) {
            try (Statement st = c.createStatement()) {
                st.execute("TRUNCATE task CASCADE");
                st.execute("DELETE FROM plan_calendar");
                st.execute("DELETE FROM plan_member");
                st.execute("DELETE FROM plan");
                st.execute("INSERT INTO plan (id, plan_code, plan_name, batch_no,"
                    + " cutover_start, cutover_finish, calendar_id, status, created_by, updated_by)"
                    + " VALUES (1, 'P-PERF', '性能计划', 'B-1',"
                    + " '2026-12-13T00:00:00Z', '2026-12-14T00:00:00Z', 1, 'DRAFT', 0, 0)");
            }
            seed(c);
        }
        session = factory.openSession();
        queryService = new TaskQueryService(
            new MyBatisTaskRepository(session.getMapper(TaskMapper.class)),
            new MyBatisPlanRepository(session.getMapper(PlanMapper.class)));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    @DisplayName("5000 任务、3 层展开，P95 ≤ 400ms")
    void threeLevelExpandMeetsP95() {
        // 预热一轮：首轮包含 MyBatis 语句解析与连接建立，计入 P95 会失真
        List<TaskQueryService.TaskNode> roots = queryService.children(1L, null);
        assertThat(roots).hasSize(TOPS);

        Long firstTop = roots.get(0).taskPk();
        List<TaskQueryService.TaskNode> level2 = queryService.children(1L, firstTop);
        assertThat(level2).hasSize(CHILDREN);
        Long firstChild = level2.get(0).taskPk();
        List<TaskQueryService.TaskNode> level3 = queryService.children(1L, firstChild);
        assertThat(level3).hasSize(GRANDCHILDREN);

        // hasChildren 必须靠 hasChildren 标记区分，而不是靠"我这层有没有返回行"
        assertThat(roots).allMatch(TaskQueryService.TaskNode::hasChildren);
        assertThat(level3).noneMatch(TaskQueryService.TaskNode::hasChildren);

        long[] samples = new long[ROUNDS];
        for (int i = 0; i < ROUNDS; i++) {
            long begin = System.nanoTime();
            queryService.children(1L, null);
            queryService.children(1L, firstTop);
            queryService.children(1L, firstChild);
            samples[i] = (System.nanoTime() - begin) / 1_000_000L;
        }
        java.util.Arrays.sort(samples);
        long p95 = samples[(int) Math.ceil(ROUNDS * 0.95) - 1];
        long max = samples[ROUNDS - 1];

        System.out.println("[T-S1-11] 3 层展开 P95=" + p95 + "ms max=" + max + "ms"
            + " median=" + samples[ROUNDS / 2] + "ms（" + totalRows() + " 任务）");
        assertThat(p95)
            .as("M2 门禁：5000 任务 3 层展开 P95 应 ≤400ms，实测 %dms（max %dms）", p95, max)
            .isLessThanOrEqualTo(P95_BUDGET_MS);
    }

    @Test
    @DisplayName("整树扁平列表 5000+ 行一次取完不超过 1s")
    void flatListUnderOneSecond() {
        queryService.list(1L); // 预热

        long begin = System.nanoTime();
        TaskQueryService.TaskList list = queryService.list(1L);
        long costMs = (System.nanoTime() - begin) / 1_000_000L;

        System.out.println("[T-S1-11] 整树列表 " + list.total() + " 行耗时 " + costMs + "ms");
        assertThat(list.total()).isEqualTo(totalRows());
        assertThat(costMs).isLessThanOrEqualTo(1_000L);
    }

    private int totalRows() {
        return TOPS + TOPS * CHILDREN + TOPS * CHILDREN * GRANDCHILDREN;
    }

    // ------------------------------------------------------------------

    /** 批量灌数据：逐条 insert 会跑成分钟级，这里用 JDBC batch。 */
    private void seed(Connection c) throws Exception {
        String sql = "INSERT INTO task (task_id, plan_id, parent_id, wbs_code, sort_no, level,"
            + " is_summary, name, duration_minutes, created_by, updated_by)"
            + " VALUES (?, 1, ?, ?, ?, ?, ?, ?, ?, 0, 0)";
        long seq = 0;
        try (PreparedStatement ps = c.prepareStatement(sql,
            Statement.RETURN_GENERATED_KEYS)) {
            for (int i = 1; i <= TOPS; i++) {
                long topPk = insert(ps, ++seq, null, String.valueOf(i), i, 1, true);
                for (int j = 1; j <= CHILDREN; j++) {
                    String childWbs = i + "." + j;
                    long childPk = insert(ps, ++seq, topPk, childWbs, j, 2, true);
                    for (int k = 1; k <= GRANDCHILDREN; k++) {
                        insert(ps, ++seq, childPk, childWbs + "." + k, k, 3, false);
                    }
                }
            }
        }
        try (Statement st = c.createStatement()) {
            // is_summary 由规则派生，这里按"有孩子即汇总"直接对齐，避免与校验器口径不一致
            st.execute("UPDATE task p SET is_summary = true WHERE EXISTS ("
                + " SELECT 1 FROM task ch WHERE ch.parent_id = p.id AND ch.deleted_at IS NULL)");
        }
    }

    private long insert(PreparedStatement ps, long seq, Long parentPk, String wbs,
                        int sortNo, int level, boolean summary) throws Exception {
        ps.setString(1, String.format("%06d", seq));
        if (parentPk == null) {
            ps.setNull(2, java.sql.Types.BIGINT);
        } else {
            ps.setLong(2, parentPk);
        }
        ps.setString(3, wbs);
        ps.setInt(4, sortNo);
        ps.setInt(5, level);
        ps.setBoolean(6, summary);
        ps.setString(7, "任务" + wbs);
        ps.setInt(8, 60);
        ps.executeUpdate();
        try (java.sql.ResultSet keys = ps.getGeneratedKeys()) {
            keys.next();
            return keys.getLong(1);
        }
    }
}
