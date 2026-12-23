package com.bank.cutplan.infrastructure.task.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.application.gantt.GanttQueryService;
import com.bank.cutplan.application.gantt.GanttWindow;
import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanRepository;
import com.bank.cutplan.infrastructure.plan.persistence.PlanMapper;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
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
 * 甘特视窗取数的真库验证（T-S3-06，A-14）。
 *
 * <p>为什么必须打真库：视窗裁剪的语义全在 SQL 里——{@code plan_finish >= 起 AND
 * plan_start <= 止} 是「与视窗有交集」，不是「完全落在视窗内」。
 * 这两种写法在内存仓储里根本区分不出来（内存实现按同一段谓词写的，
 * 写错了测试也会一起错）。唯一能证伪的是让 PG 执行这句 SQL。
 *
 * <p>另外还验了两件容易出事的事：
 * <ul>
 *   <li>分页：offset 翻页不重不漏（漏一条会让甘特少一根条）；</li>
 *   <li>依赖裁剪：两端不在同一页的依赖不能返回——返回了前端就画一条指向
 *       不存在的条的线，箭头悬在半空。</li>
 * </ul>
 */
class GanttWindowQueryIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MyBatisTaskRepository taskRepo;
    private MyBatisDependencyRepository depRepo;
    private GanttQueryService ganttQueryService;
    private long planId;

    /** 视窗基准时刻：2026-12-20 00:00Z。 */
    private static final Instant BASE = Instant.parse("2026-12-20T00:00:00Z");

    @BeforeAll
    static void initSchema() {
        Flyway.configure()
            .dataSource(URL, USER, PASSWORD)
            .locations("classpath:db/migration")
            .baselineOnMigrate(true)
            .load()
            .migrate();

        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver", URL, USER, PASSWORD);
        Environment env = new Environment("test", new JdbcTransactionFactory(), ds);
        Configuration cfg = new Configuration(env);
        try (InputStream in = GanttWindowQueryIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        // 注解式 mapper 必须显式注册，否则 getMapper 抛「not known to the MapperRegistry」
        cfg.addMapper(DependencyMapper.class);
        cfg.addMapper(PlanMapper.class);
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
                + " VALUES (1, 'P-GANTT', '甘特视窗测试', 'B-1',"
                + " '2026-12-20T00:00:00Z', '2026-12-21T00:00:00Z', 1, 'DRAFT', 0, 0)");
        }
        planId = 1L;
        session = factory.openSession();
        taskRepo = new MyBatisTaskRepository(session.getMapper(TaskMapper.class));
        depRepo = new MyBatisDependencyRepository(session.getMapper(DependencyMapper.class));
        MyBatisPlanRepository planRepo =
            new MyBatisPlanRepository(session.getMapper(PlanMapper.class));
        ganttQueryService = new GanttQueryService(taskRepo, depRepo, planRepo);
    }

    @AfterEach
    void tearDown() {
        // 必须关：只读事务握着 ACCESS SHARE 锁，下一个用例的 TRUNCATE 会一直等锁
        if (session != null) {
            session.close();
        }
    }

    private Task newTask(String taskNo, String wbs, int sortNo, Instant start, Instant finish) {
        Task task = Task.create(planId, TaskId.ofSequence(Long.parseLong(taskNo)),
            "任务" + wbs, null, WbsCode.of(wbs), sortNo);
        task.applySchedule(TimeRange.of(start, finish), ChangeCause.CASCADE);
        return task;
    }

    @Test
    @DisplayName("R-07 视窗取数走排序索引，不再为排序把整计划取出来")
    void 视窗取数走排序索引() throws Exception {
        // 行数少了优化器一定选 seq scan（成本模型如此），所以先铺够量
        List<Task> tasks = new java.util.ArrayList<>();
        for (int i = 1; i <= 3000; i++) {
            tasks.add(newTask(String.valueOf(i), String.valueOf(i), i,
                BASE.plusSeconds(i * 60L), BASE.plusSeconds(i * 60L + 600)));
        }
        taskRepo.saveAll(tasks);
        session.commit();

        String plan;
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("ANALYZE task");
            StringBuilder sb = new StringBuilder();
            try (java.sql.ResultSet rs = st.executeQuery(
                "EXPLAIN SELECT id FROM task"
                    + " WHERE plan_id = " + planId + " AND deleted_at IS NULL"
                    + " AND plan_finish >= '2000-01-01' AND plan_start <= '2100-01-01'"
                    + " ORDER BY plan_start ASC, wbs_code ASC LIMIT 200 OFFSET 0")) {
                while (rs.next()) {
                    sb.append(rs.getString(1)).append('\n');
                }
            }
            plan = sb.toString();
        }

        assertThat(plan)
            .as("索引没被用上说明这条排序又回到了「取全量再排」，深翻页会重新落盘")
            .contains("idx_task_gantt_order")
            .doesNotContain("Sort Key");
    }

    @Test
    @DisplayName("视窗裁剪按「与视窗有交集」：跨边界的任务必须命中")
    void 跨边界任务命中视窗() {
        // 三个任务：完全在视窗内 / 跨左边界 / 跨右边界 / 完全在视窗外
        Task inside = newTask("1", "1", 1, BASE.plusSeconds(3600), BASE.plusSeconds(7200));
        Task crossLeft = newTask("2", "2", 2, BASE.minusSeconds(3600), BASE.plusSeconds(3600));
        Task crossRight = newTask("3", "3", 3, BASE.plusSeconds(7200), BASE.plusSeconds(10800));
        Task outside = newTask("4", "4", 4, BASE.plusSeconds(86400), BASE.plusSeconds(90000));
        taskRepo.saveAll(List.of(inside, crossLeft, crossRight, outside));
        session.commit();

        Instant viewStart = BASE;
        Instant viewEnd = BASE.plusSeconds(7200);

        List<Task> hit = taskRepo.findByPlanWindow(planId, viewStart, viewEnd, 100, 0);

        assertThat(hit).extracting(Task::taskId)
            .containsExactlyInAnyOrder(
                TaskId.ofSequence(1L), TaskId.ofSequence(2L), TaskId.ofSequence(3L));
        assertThat(taskRepo.countByPlanWindow(planId, viewStart, viewEnd)).isEqualTo(3);
    }

    @Test
    @DisplayName("分页不重不漏：两页拼起来等于全量，且顺序稳定")
    void 分页不重不漏() {
        List<Task> tasks = new java.util.ArrayList<>();
        for (int i = 1; i <= 25; i++) {
            tasks.add(newTask(String.valueOf(i), String.valueOf(i), i,
                BASE.plusSeconds(i * 60L), BASE.plusSeconds(i * 60L + 600)));
        }
        taskRepo.saveAll(tasks);
        session.commit();

        Instant viewStart = BASE.minusSeconds(3600);
        Instant viewEnd = BASE.plusSeconds(86400);

        List<Task> page1 = taskRepo.findByPlanWindow(planId, viewStart, viewEnd, 10, 0);
        List<Task> page2 = taskRepo.findByPlanWindow(planId, viewStart, viewEnd, 10, 10);
        List<Task> page3 = taskRepo.findByPlanWindow(planId, viewStart, viewEnd, 10, 20);

        List<TaskId> paged = new java.util.ArrayList<>();
        page1.forEach(t -> paged.add(t.taskId()));
        page2.forEach(t -> paged.add(t.taskId()));
        page3.forEach(t -> paged.add(t.taskId()));

        assertThat(paged).hasSize(25).doesNotHaveDuplicates();
        assertThat(paged).containsExactlyElementsOf(
            tasks.stream().map(Task::taskId).toList());
        assertThat(taskRepo.countByPlanWindow(planId, viewStart, viewEnd)).isEqualTo(25);
    }

    @Test
    @DisplayName("甘特视窗接口：任务与依赖一起返回，跨页依赖不返回")
    void 视窗接口同时返回任务与依赖() {
        Task a = newTask("1", "1", 1, BASE.plusSeconds(0), BASE.plusSeconds(3600));
        Task b = newTask("2", "2", 2, BASE.plusSeconds(3600), BASE.plusSeconds(7200));
        Task c = newTask("3", "3", 3, BASE.plusSeconds(7200), BASE.plusSeconds(10800));
        taskRepo.saveAll(List.of(a, b, c));
        session.commit();

        depRepo.save(com.bank.cutplan.task.domain.model.Dependency
            .create(planId, a.id(), b.id(), "FS", 0));
        depRepo.save(com.bank.cutplan.task.domain.model.Dependency
            .create(planId, b.id(), c.id(), "FS", 0));
        session.commit();

        // 前两页：a、b 在页内，c 不在（依赖 b→c 跨页，不能返回）
        GanttWindow window = ganttQueryService.load(planId,
            BASE.minusSeconds(3600), BASE.plusSeconds(7200), 1, 2);

        assertThat(window.planId()).isEqualTo(planId);
        assertThat(window.tasks()).hasSize(2);
        assertThat(window.total()).isEqualTo(3);
        assertThat(window.dependencies()).hasSize(1);
        assertThat(window.dependencies().get(0).predecessorId()).isEqualTo(a.id());
        assertThat(window.dependencies().get(0).successorId()).isEqualTo(b.id());
    }

    @Test
    @DisplayName("视窗右边界早于左边界：直接拒绝，不返回半个窗口")
    void 非法视窗被拒绝() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ganttQueryService.load(
            planId, BASE.plusSeconds(3600), BASE, 1, 10))
            .isInstanceOf(com.bank.cutplan.shared.BusinessException.class);
    }

    @Test
    @DisplayName("软删的任务不出现在视窗里")
    void 软删任务不进视窗() throws Exception {
        Task t = newTask("1", "1", 1, BASE, BASE.plusSeconds(3600));
        taskRepo.saveAll(List.of(t));
        session.commit();

        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("UPDATE task SET deleted_at = now() WHERE id = " + t.id());
        }

        assertThat(taskRepo.findByPlanWindow(planId, BASE.minusSeconds(3600),
            BASE.plusSeconds(3600), 10, 0)).isEmpty();
        assertThat(taskRepo.countByPlanWindow(planId, BASE.minusSeconds(3600),
            BASE.plusSeconds(3600))).isZero();
    }
}
