package com.bank.cutplan.infrastructure.task.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.repository.ScheduleUpdate;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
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
 * 重算批量写回集成测试（T-S2-10），跑真实 PostgreSQL。
 *
 * <p>要验的是两件只有真库才能确认的事：UNNEST 一次提交能不能把时间与工期写准
 * （含 timestamptz 的时区往返），以及版本对不上的行会不会被跳过。
 */
class ScheduleUpdateBatchIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MyBatisTaskRepository repo;
    private long t1;
    private long t2;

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
        try (InputStream in = ScheduleUpdateBatchIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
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
                + " VALUES (1, 'P-SCH', '批量重算测试计划', 'B-1',"
                + " '2026-12-13T00:00:00Z', '2026-12-14T00:00:00Z', 1, 'DRAFT', 0, 0)");
            st.execute("INSERT INTO task (task_id, plan_id, wbs_code, sort_no, level, name,"
                + " duration_minutes, plan_start, plan_finish, version, created_by, updated_by)"
                + " VALUES ('000001', 1, '1', 1, 1, '任务1', 60,"
                + " '2026-12-20T01:00:00Z', '2026-12-20T02:00:00Z', 3, 0, 0),"
                + " ('000002', 1, '2', 2, 1, '任务2', 60,"
                + " '2026-12-20T02:00:00Z', '2026-12-20T03:00:00Z', 5, 0, 0)");
            try (java.sql.ResultSet rs = st.executeQuery(
                "SELECT id FROM task ORDER BY wbs_code")) {
                rs.next();
                t1 = rs.getLong(1);
                rs.next();
                t2 = rs.getLong(1);
            }
        }
        session = factory.openSession(true);
        repo = new MyBatisTaskRepository(session.getMapper(TaskMapper.class));
    }

    @Test
    @DisplayName("S-03 派生字段批量写：真库写入 boolean/integer，全 null 时写 NULL，version 不动")
    void derivedBatchWritesFlagsWithNullFloat() throws Exception {
        int affected = repo.updateDerivedBatch(List.of(
            new TaskRepository.DerivedUpdate(t1, true, 0),
            new TaskRepository.DerivedUpdate(t2, false, 60)), 7L);
        assertThat(affected).isEqualTo(2);
        assertThat(column(t1, "is_critical")).isEqualTo("t");
        assertThat(column(t1, "total_float_minutes")).isEqualTo("0");
        assertThat(column(t1, "version")).isEqualTo("3");
        assertThat(column(t2, "is_critical")).isEqualTo("f");
        assertThat(column(t2, "total_float_minutes")).isEqualTo("60");

        // 单个未排期任务：critical=false、float=null（整列 null 的数组也得能转成 integer[]）
        repo.updateDerivedBatch(List.of(
            new TaskRepository.DerivedUpdate(t1, false, null)), 7L);
        assertThat(column(t1, "is_critical")).isEqualTo("f");
        assertThat(column(t1, "total_float_minutes")).isNull();
        assertThat(column(t1, "version")).isEqualTo("3");

        assertThat(repo.updateDerivedBatch(null, 1L)).isZero();
        assertThat(repo.updateDerivedBatch(List.of(), 1L)).isZero();
    }

    @Test
    @DisplayName("S-05 派生字段读回：真库按主键回传 is_critical / total_float，NULL 时差不当 0")
    void findScheduleDerivedReadsStoredFlags() {
        repo.updateDerivedBatch(List.of(
            new TaskRepository.DerivedUpdate(t1, true, 0),
            new TaskRepository.DerivedUpdate(t2, false, -30)), 7L);

        List<TaskRepository.ScheduleDerived> rows =
            repo.findScheduleDerived(List.of(t1, t2));

        assertThat(rows).hasSize(2);
        TaskRepository.ScheduleDerived first = rows.stream()
            .filter(r -> r.taskPk().equals(t1)).findFirst().orElseThrow();
        TaskRepository.ScheduleDerived second = rows.stream()
            .filter(r -> r.taskPk().equals(t2)).findFirst().orElseThrow();
        assertThat(first.critical()).isTrue();
        assertThat(first.totalFloatMinutes()).isZero();
        assertThat(second.critical()).isFalse();
        assertThat(second.totalFloatMinutes()).isEqualTo(-30);

        // 时差全为 NULL 的写回：读回仍是 null，不得被当 0（否则页面会把「未算」画成关键）
        repo.updateDerivedBatch(List.of(
            new TaskRepository.DerivedUpdate(t2, false, null)), 7L);
        assertThat(repo.findScheduleDerived(List.of(t2)).get(0).totalFloatMinutes()).isNull();
        assertThat(repo.findScheduleDerived(null)).isEmpty();
        assertThat(repo.findScheduleDerived(List.of())).isEmpty();
    }

    @Test
    @DisplayName("S-13e2b2 归一来源落库：只改传入行的来源/约束，version 与同批其他行不动")
    void normalizeTimeSourceWritesSourceAndConstraint() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            // 两行都先造成「人工指定 + MSO 钉住」的脏状态
            st.execute("UPDATE task SET time_source = 'MANUAL', time_source_by = 7,"
                + " time_source_at = now(), constraint_type = 'MSO',"
                + " constraint_date = '2026-12-20T01:00:00Z'");
        }

        int affected = repo.normalizeTimeSource(List.of(t1), 9L);

        assertThat(affected).isEqualTo(1);
        assertThat(column(t1, "time_source")).isEqualTo("SCHEDULED");
        assertThat(column(t1, "time_source_by")).isNull();
        assertThat(column(t1, "time_source_at")).isNull();
        assertThat(column(t1, "constraint_type")).isEqualTo("ASAP");
        assertThat(column(t1, "constraint_date")).isNull();
        // version 不推：version 由同一次应用的 updateScheduleBatch 推过一格
        assertThat(column(t1, "version")).isEqualTo("3");
        // 同批的其他行一概不碰（否则会把合法的人工种子静默改掉）
        assertThat(column(t2, "time_source")).isEqualTo("MANUAL");
        assertThat(column(t2, "time_source_by")).isEqualTo("7");
        assertThat(column(t2, "constraint_type")).isEqualTo("MSO");

        assertThat(repo.normalizeTimeSource(List.of(), 9L)).isZero();
        assertThat(repo.normalizeTimeSource(null, 9L)).isZero();
    }

    private static String column(long taskPk, String col) throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement();
             java.sql.ResultSet rs = st.executeQuery(
                 "SELECT " + col + " FROM task WHERE id = " + taskPk)) {
            rs.next();
            return rs.getString(1);
        }
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    @DisplayName("批量写：一次提交改两行的时间与工期，版本各自 +1")
    void batchWriteUpdatesRows() {
        List<ScheduleUpdate> updates = List.of(
            new ScheduleUpdate(t1, Instant.parse("2026-12-20T05:00:00Z"),
                Instant.parse("2026-12-20T06:00:00Z"), 120, 3),
            new ScheduleUpdate(t2, Instant.parse("2026-12-20T06:00:00Z"),
                Instant.parse("2026-12-20T07:00:00Z"), 60, 5));

        int affected = repo.updateScheduleBatch(updates, 7L);

        assertThat(affected).isEqualTo(2);
        Task first = repo.findById(t1).orElseThrow();
        assertThat(first.planTime().start()).isEqualTo(Instant.parse("2026-12-20T05:00:00Z"));
        assertThat(first.planTime().finish()).isEqualTo(Instant.parse("2026-12-20T06:00:00Z"));
        assertThat(first.duration().minutes()).isEqualTo(120);
        assertThat(first.version()).isEqualTo(4);
        Task second = repo.findById(t2).orElseThrow();
        assertThat(second.planTime().start()).isEqualTo(Instant.parse("2026-12-20T06:00:00Z"));
        assertThat(second.version()).isEqualTo(6);
    }

    @Test
    @DisplayName("版本漂移：对不上的那行不写，返回行数少于入参条数")
    void driftedRowIsSkipped() {
        List<ScheduleUpdate> updates = List.of(
            new ScheduleUpdate(t1, Instant.parse("2026-12-20T05:00:00Z"),
                Instant.parse("2026-12-20T06:00:00Z"), null, 3),
            new ScheduleUpdate(t2, Instant.parse("2026-12-20T06:00:00Z"),
                Instant.parse("2026-12-20T07:00:00Z"), null, 99));

        int affected = repo.updateScheduleBatch(updates, 7L);

        // 第二行的期望版本是 99，库里是 5 → 写不到
        assertThat(affected).isEqualTo(1);
        Task first = repo.findById(t1).orElseThrow();
        assertThat(first.planTime().start()).isEqualTo(Instant.parse("2026-12-20T05:00:00Z"));
        Task second = repo.findById(t2).orElseThrow();
        assertThat(second.planTime().start()).isEqualTo(Instant.parse("2026-12-20T02:00:00Z"));
    }

    @Test
    @DisplayName("工期传 null：只挪时间，工期保持原值")
    void nullDurationKeepsEffort() {
        List<ScheduleUpdate> updates = List.of(
            new ScheduleUpdate(t1, Instant.parse("2026-12-20T05:00:00Z"),
                Instant.parse("2026-12-20T06:00:00Z"), null, 3));

        int affected = repo.updateScheduleBatch(updates, 7L);

        assertThat(affected).isEqualTo(1);
        Task first = repo.findById(t1).orElseThrow();
        assertThat(first.duration().minutes()).isEqualTo(60);
    }

    @Test
    @DisplayName("按主键批量取：一次 IN 查询拿全，顺序按 id 升序")
    void findByIdsReturnsRows() {
        List<Task> tasks = repo.findByIds(List.of(t2, t1));

        assertThat(tasks).hasSize(2);
        assertThat(tasks.get(0).id()).isEqualTo(t1);
        assertThat(tasks.get(1).id()).isEqualTo(t2);
        assertThat(repo.findByIds(List.of())).isEmpty();
    }

    @Test
    @DisplayName("回退首次排程：计划时间写回 null（回到「本来就没有计划时间」）")
    void nullPlanTimeClearsSchedule() {
        List<ScheduleUpdate> updates = List.of(
            new ScheduleUpdate(t1, null, null, 60, 3));

        int affected = repo.updateScheduleBatch(updates, 7L);

        assertThat(affected).isEqualTo(1);
        Task first = repo.findById(t1).orElseThrow();
        assertThat(first.planTime()).isNull();
        assertThat(first.version()).isEqualTo(4);
    }
}
