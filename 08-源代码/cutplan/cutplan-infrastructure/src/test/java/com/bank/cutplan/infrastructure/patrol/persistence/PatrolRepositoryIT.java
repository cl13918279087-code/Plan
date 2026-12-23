package com.bank.cutplan.infrastructure.patrol.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import com.bank.cutplan.patrol.domain.model.PlanTaskStructure;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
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
 * 巡检取数集成测试（T-S4-08），跑真实 PostgreSQL（Testcontainers）。
 *
 * <p>巡检是**半夜叫人的依据**，取数口径错一条就会天天误报或漏报：
 * <ol>
 *   <li>已软删的计划下的任务必须排除——孤儿任务拿去比 WBS，只会制造一天几十条假警报；</li>
 *   <li>已软删的任务同样排除，否则「删了又删」的历史版本会被当成重复编号；</li>
 *   <li>重复编号的口径必须与结构行一致：同一份巡检里不能两套过滤条件。</li>
 * </ol>
 *
 * <p><b>关于重复编号怎么造。</b>库上有 {@code uk_task_taskid_global} 唯一索引，
 * 正常写入不可能出现重复——这条巡检恰恰是给「索引被人删过 / 迁移期间写入」这类
 * 事故兜底的。所以测试里先临时摘掉索引造出脏数据，断言后再装回去。
 */
class PatrolRepositoryIT {

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MyBatisPatrolRepository repo;

    @BeforeAll
    static void initSchema() {
        PostgresTestSupport.migrate();
        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver",
            PostgresTestSupport.url(), PostgresTestSupport.username(),
            PostgresTestSupport.password());
        Configuration cfg = new Configuration(
            new Environment("it", new JdbcTransactionFactory(), ds));
        // 与 bootstrap 的 application.yml 一致：PatrolMapper 的 resultType 依赖它把
        // plan_id 映射到 planId；关掉这个开关，行对象里全是 null（且不会报错，只会静默错）
        cfg.setMapUnderscoreToCamelCase(true);
        try (InputStream in = PatrolRepositoryIT.class.getClassLoader()
            .getResourceAsStream("mapper/patrol/PatrolMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/patrol/PatrolMapper.xml", cfg.getSqlFragments())
                .parse();
        } catch (Exception e) {
            throw new IllegalStateException("PatrolMapper.xml 加载失败", e);
        }
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement()) {
            st.execute("TRUNCATE TABLE task RESTART IDENTITY CASCADE");
            st.execute("TRUNCATE TABLE plan RESTART IDENTITY CASCADE");
            // 计划 1、2 正常；计划 3 已软删（其下任务不应出现在巡检里）
            st.execute(plan(1, "P-1", null));
            st.execute(plan(2, "P-2", null));
            st.execute(plan(3, "P-3", "2026-12-23T00:00:00Z"));

            st.execute(task(1, "000001", 1, null, "1", 1, 1, null));
            st.execute(task(2, "000002", 1, 1L, "1.1", 1, 2, null));
            st.execute(task(5, "000005", 2, null, "1", 1, 1, null));
            // 计划 3 已软删：它下面的任务必须被排除
            st.execute(task(3, "000003", 3, null, "1", 1, 1, null));
            // 计划 1 下已软删的任务：也必须被排除
            st.execute(task(4, "000004", 1, null, "2", 2, 1, "2026-12-23T00:00:00Z"));
        }
        session = factory.openSession(true);
        repo = new MyBatisPatrolRepository(session.getMapper(PatrolMapper.class));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    /**
     * 摘下全局唯一索引 → 执行「造数 + 断言」→ 清掉脏数据 → 把索引装回去。
     *
     * <p>断言必须在这个 lambda 里做：{@code finally} 会把造的重复行删掉，
     * 拿到外面断言就只能看到干净数据（第一版就是这么写错的）。
     */
    private static void withCorruptedTaskIds(ThrowingRunnable body) throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement()) {
            st.execute("DROP INDEX IF EXISTS uk_task_taskid_global");
            try {
                body.run();
            } finally {
                // 先清掉自己造的重复行，否则重建唯一索引会失败（脏数据本身就是要测的东西）
                st.execute("DELETE FROM task WHERE id >= 6");
                st.execute("CREATE UNIQUE INDEX IF NOT EXISTS uk_task_taskid_global"
                    + " ON task(task_id) WHERE deleted_at IS NULL");
            }
        }
    }

    /** 允许抛出受检异常的 lambda。 */
    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static String plan(long id, String code, String deletedAt) {
        return "INSERT INTO plan (id, plan_code, plan_name, batch_no, cutover_start, cutover_finish,"
            + " calendar_id, status, plan_version, created_by, updated_by, deleted_at)"
            + " VALUES (" + id + ", '" + code + "', '计划" + id + "', 'B-" + id + "',"
            + " '2026-12-20T00:00:00Z', '2026-12-21T00:00:00Z', 1, 'DRAFT', 0, 0, 0,"
            + (deletedAt == null ? " NULL)" : " '" + deletedAt + "')");
    }

    private static String task(long id, String taskId, long planId, Long parentId, String wbs,
                               int sortNo, int level, String deletedAt) {
        return "INSERT INTO task (id, task_id, plan_id, parent_id, wbs_code, sort_no, level, name,"
            + " duration_minutes, constraint_type, status, progress, version, created_by, updated_by,"
            + " deleted_at) VALUES (" + id + ", '" + taskId + "', " + planId + ","
            + (parentId == null ? " NULL" : " " + parentId) + ", '" + wbs + "', " + sortNo + ","
            + " " + level + ", '任务" + id + "', 0, 'ASAP', 'NOT_STARTED', 0, 0, 0, 0,"
            + (deletedAt == null ? " NULL)" : " '" + deletedAt + "')");
    }

    @Test
    @DisplayName("只取「未删计划 + 未删任务」：孤儿任务会让巡检天天误报 WBS 漂移")
    void excludesDeletedPlansAndTasks() {
        List<PlanTaskStructure> rows = repo.loadAllStructures();

        assertThat(rows).extracting(PlanTaskStructure::taskPk)
            .containsExactlyInAnyOrder(1L, 2L, 5L);
        // 计划 3 已软删，其任务（taskPk=3）不出现；因此只剩计划 1、2
        assertThat(rows).extracting(PlanTaskStructure::planId).containsOnly(1L, 2L);
    }

    @Test
    @DisplayName("字段映射完整：父任务、WBS、排序号、层级都要带出（少一个就判不出漂移）")
    void mapsAllStructureFields() {
        PlanTaskStructure child = repo.loadAllStructures().stream()
            .filter(r -> r.taskPk() == 2L).findFirst().orElseThrow();

        assertThat(child.taskId()).isEqualTo("000002");
        assertThat(child.parentPk()).isEqualTo(1L);
        assertThat(child.wbsCode()).isEqualTo("1.1");
        assertThat(child.sortNo()).isEqualTo(1);
        assertThat(child.level()).isEqualTo(2);
    }

    @Test
    @DisplayName("重复编号：库里真被写入重复时能查出来（这是给索引被删过的事故兜底的）")
    void findsDuplicatedTaskIds() throws Exception {
        withCorruptedTaskIds(() -> {
            try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
                PostgresTestSupport.username(), PostgresTestSupport.password());
                 Statement st = c.createStatement()) {
                st.execute(task(6, "000001", 2, null, "2", 2, 1, null));
            }
            assertThat(repo.findDuplicatedTaskIds()).containsExactly("000001");
            // 只出现一次的编号不该出现
            assertThat(repo.findDuplicatedTaskIds()).doesNotContain("000002");
        });
    }

    @Test
    @DisplayName("已软删任务不参与重复判定：删掉的那一条不该让剩余的一条变成「重复」")
    void deletedTasksDoNotCountAsDuplicates() throws Exception {
        withCorruptedTaskIds(() -> {
            try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
                PostgresTestSupport.username(), PostgresTestSupport.password());
                 Statement st = c.createStatement()) {
                st.execute(task(6, "000001", 2, null, "2", 2, 1, "2026-12-23T00:00:00Z"));
            }
            // 第 6 条已软删，剩下计划 1 的那条不算重复
            assertThat(repo.findDuplicatedTaskIds()).doesNotContain("000001");
        });
    }

    @Test
    @DisplayName("已软删计划下的任务不计入重复：口径必须与结构行一致（L-73）")
    void deletedPlanTasksDoNotCountAsDuplicates() throws Exception {
        withCorruptedTaskIds(() -> {
            try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
                PostgresTestSupport.username(), PostgresTestSupport.password());
                 Statement st = c.createStatement()) {
                // 计划 3 已软删，这条 000001 与计划 1 的编号相同
                st.execute(task(6, "000001", 3, null, "2", 2, 1, null));
            }
            // 计划 3 已删，它的 000001 不该把计划 1 的 000001 拖成「重复」（L-73）
            assertThat(repo.findDuplicatedTaskIds()).doesNotContain("000001");
        });
    }

    @Test
    @DisplayName("空库：返回空列表而不是 null（巡检第一天的真实场景）")
    void emptyDatabase() throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement()) {
            st.execute("TRUNCATE TABLE task RESTART IDENTITY CASCADE");
        }

        assertThat(repo.loadAllStructures()).isEmpty();
        assertThat(repo.findDuplicatedTaskIds()).isEmpty();
    }
}