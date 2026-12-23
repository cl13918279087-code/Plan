package com.bank.cutplan.infrastructure.schedule.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.application.schedule.PreviewResult;
import com.bank.cutplan.application.schedule.ReschedulePorts;
import com.bank.cutplan.application.schedule.RescheduleService;
import com.bank.cutplan.application.schedule.ScheduleMetricsRecorder;
import com.bank.cutplan.application.schedule.SeedChange;
import com.bank.cutplan.infrastructure.audit.persistence.AuditLogMapper;
import com.bank.cutplan.infrastructure.audit.persistence.MyBatisAuditLogRepository;
import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanCalendarRepository;
import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanRepository;
import com.bank.cutplan.infrastructure.plan.persistence.PlanCalendarMapper;
import com.bank.cutplan.infrastructure.plan.persistence.PlanMapper;
import com.bank.cutplan.infrastructure.task.persistence.DependencyMapper;
import com.bank.cutplan.infrastructure.task.persistence.MyBatisDependencyRepository;
import com.bank.cutplan.infrastructure.task.persistence.MyBatisTaskRepository;
import com.bank.cutplan.infrastructure.task.persistence.TaskMapper;
import com.bank.cutplan.schedule.domain.model.SchedulePreview;
import com.bank.cutplan.schedule.domain.repository.PreviewStore;
import com.bank.cutplan.task.domain.model.ChangeCause;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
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
 * 重算预览性能验证（T-S2-14，M3 门禁证据）。
 *
 * <p>验收指标：5000 任务 / 15000 依赖规模下，一次重算预览 P95 ≤ 3s，
 * 其中内存计算（闭包 + 正推）≤ 100ms。
 *
 * <p>为什么必须连真库跑：预览的耗时大头在加载（两条全表查询 + 反序列化），
 * 内存仓储测出来的数字对这条指标没有意义。数据形态取「一条主链 + 每节点两条旁支」，
 * 闭包能覆盖全图 5000 个节点，与设计 §5.4.8 的预算口径一致。
 */
class ReschedulePerfIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();

    private static final int TASKS = 5000;
    /** 每个节点 3 条出边（1 条主链 + 2 条旁支），共约 15000 条依赖。 */
    private static final int EDGES_PER_NODE = 3;
    private static final int ROUNDS = 20;
    private static final long P95_BUDGET_MS = 3_000L;
    private static final long COMPUTE_BUDGET_MS = 100L;

    private static SqlSessionFactory factory;

    private SqlSession session;
    private RescheduleService rescheduleService;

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
        cfg.addMapper(PlanCalendarMapper.class);
        cfg.addMapper(DependencyMapper.class);
        cfg.addMapper(ChangeSetMapper.class);
        cfg.addMapper(AuditLogMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    private static void parse(Configuration cfg, String resource) {
        try (InputStream in = ReschedulePerfIT.class.getClassLoader()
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
                    + " VALUES (1, 'P-PERF', '重算性能计划', 'B-1',"
                    + " '2026-12-13T00:00:00Z', '2026-12-14T00:00:00Z', 1, 'DRAFT', 0, 0)");
            }
            seed(c);
        }
        session = factory.openSession(true);
        rescheduleService = new RescheduleService(
            new ReschedulePorts(
                new MyBatisTaskRepository(session.getMapper(TaskMapper.class)),
                new MyBatisDependencyRepository(session.getMapper(DependencyMapper.class)),
                new MyBatisPlanRepository(session.getMapper(PlanMapper.class)),
                new MyBatisPlanCalendarRepository(session.getMapper(PlanCalendarMapper.class)),
                new MyBatisChangeSetRepository(session.getMapper(ChangeSetMapper.class)),
                new MyBatisAuditLogRepository(session.getMapper(AuditLogMapper.class)),
                new NoopPreviewStore()),
            new com.bank.cutplan.application.schedule.TopoOrderCache(),
            new ScheduleMetricsRecorder(), Duration.ofMinutes(5));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    @DisplayName("5000 任务 / 15000 依赖，重算预览 P95 ≤ 3s，内存计算 ≤ 100ms")
    void reschedulePreviewMeetsP95() {
        List<Long> pks = seedKeys();
        Long seedPk = pks.get(0);

        // 预热一轮：首轮含语句解析与连接建立，计入 P95 会失真
        rescheduleService.preview(1L, List.of(SeedChange.ofTask(seedPk)),
            ChangeCause.MANUAL, 9L);

        List<Long> totals = new ArrayList<>(ROUNDS);
        List<Long> computes = new ArrayList<>(ROUNDS);
        int changedTasks = 0;
        for (int i = 0; i < ROUNDS; i++) {
            long beginNs = System.nanoTime();
            PreviewResult result = rescheduleService.preview(1L,
                List.of(SeedChange.ofTask(seedPk)), ChangeCause.MANUAL, 9L);
            totals.add((System.nanoTime() - beginNs) / 1_000_000);
            computes.add(result.metrics().closureMs() + result.metrics().forwardMs());
            changedTasks = result.summary().changed();
        }

        // 闭包必须覆盖全图：种子是第一个任务，出边指向后三个，逐层覆盖 5000 个节点。
        // 若这里不是 4999，说明图没建对，后面的耗时数字就没有意义。
        assertThat(changedTasks).as("重算影响的任务数").isEqualTo(TASKS - 1);

        long p95 = percentile(totals, 95);
        long computeMax = computes.stream().mapToLong(Long::longValue).max().orElse(0L);

        assertThat(p95).as("重算预览 P95（%d 轮）", ROUNDS).isLessThan(P95_BUDGET_MS);
        assertThat(computeMax).as("内存计算耗时上限").isLessThan(COMPUTE_BUDGET_MS);
        System.out.printf("重算预览性能：P95=%dms，最大=%dms，内存计算最大=%dms%n",
            p95, totals.stream().mapToLong(Long::longValue).max().orElse(0L), computeMax);
    }

    // ------------------------------------------------------------------
    // 数据准备
    // ------------------------------------------------------------------

    /** 插入 5000 个任务与约 15000 条依赖，返回任务主键（按插入顺序）。 */
    private List<Long> seed(Connection c) throws Exception {
        Instant start = Instant.parse("2026-12-20T01:00:00Z");
        List<Long> pks = new ArrayList<>(TASKS);
        try (PreparedStatement ps = c.prepareStatement(
            "INSERT INTO task (task_id, plan_id, wbs_code, sort_no, level, name,"
                + " duration_minutes, plan_start, plan_finish, version, created_by, updated_by)"
                + " VALUES (?, 1, ?, ?, 1, ?, 60, ?, ?, 0, 0, 0)")) {
            for (int i = 0; i < TASKS; i++) {
                ps.setString(1, String.format("%06d", i + 1));
                ps.setString(2, String.valueOf(i + 1));
                ps.setInt(3, i + 1);
                ps.setString(4, "任务" + i);
                ps.setObject(5, java.sql.Timestamp.from(start));
                ps.setObject(6, java.sql.Timestamp.from(start.plusSeconds(3600)));
                ps.addBatch();
                if (i % 500 == 499) {
                    ps.executeBatch();
                }
            }
            ps.executeBatch();
        }
        try (Statement st = c.createStatement();
             java.sql.ResultSet rs = st.executeQuery(
                 "SELECT id FROM task ORDER BY sort_no")) {
            while (rs.next()) {
                pks.add(rs.getLong(1));
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
            "INSERT INTO dependency (plan_id, predecessor_id, successor_id, dep_type,"
                + " lag_minutes, created_by) VALUES (1, ?, ?, 'FS', 0, 0)")) {
            for (int i = 0; i < TASKS; i++) {
                for (int e = 1; e <= EDGES_PER_NODE; e++) {
                    int target = i + e;
                    if (target >= TASKS) {
                        break;
                    }
                    ps.setLong(1, pks.get(i));
                    ps.setLong(2, pks.get(target));
                    ps.addBatch();
                }
                if (i % 500 == 499) {
                    ps.executeBatch();
                }
            }
            ps.executeBatch();
        }
        return pks;
    }

    /** 已入库的任务主键（性能用例只关心主键顺序）。 */
    private List<Long> seedKeys() {
        List<Long> pks = new ArrayList<>(TASKS);
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement();
             java.sql.ResultSet rs = st.executeQuery("SELECT id FROM task ORDER BY sort_no")) {
            while (rs.next()) {
                pks.add(rs.getLong(1));
            }
        } catch (Exception e) {
            throw new IllegalStateException("读取任务主键失败", e);
        }
        return pks;
    }

    /** P95 分位（近似的 nearest-rank 法）。 */
    private static long percentile(List<Long> values, int percentile) {
        List<Long> sorted = new ArrayList<>(values);
        sorted.sort(Long::compareTo);
        int index = (int) Math.ceil(percentile / 100.0 * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(index, sorted.size() - 1)));
    }

    /**
     * 性能用例里的预览令牌存储：不落 Redis，只为把「写令牌」这一段固定住。
     *
     * <p>用真实 Redis 会把网络往返混进耗时，而这条指标要量的是「重算本身」。
     */
    private static final class NoopPreviewStore implements PreviewStore<SchedulePreview> {

        private SchedulePreview last;

        @Override
        public void put(String scope, String token, SchedulePreview payload, Duration ttl) {
            this.last = payload;
        }

        @Override
        public java.util.Optional<SchedulePreview> take(String scope, String token) {
            return java.util.Optional.ofNullable(last);
        }

        @Override
        public java.util.Optional<SchedulePreview> peek(String scope, String token) {
            return java.util.Optional.ofNullable(last);
        }
    }
}
