package com.bank.cutplan.infrastructure.task.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.application.task.EditLockService;
import com.bank.cutplan.application.task.MoveTaskCommand;
import com.bank.cutplan.application.task.TaskStructureService;
import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanRepository;
import com.bank.cutplan.infrastructure.plan.persistence.PlanMapper;
import com.bank.cutplan.task.domain.repository.InMemoryEditLockStore;
import com.bank.cutplan.task.domain.service.HierarchyValidator;
import com.bank.cutplan.task.domain.service.WbsOrchestrator;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 跨父移动性能验证（T-S1-12，M2 门禁证据）。
 *
 * <p>验收指标：1000 节点规模的子树跨父移动 &lt; 2s。
 *
 * <p>为什么要单独测这一条：移动一棵 1000 节点的子树不是「改一行」，
 * 而是「子树全部换前缀 + 新旧两侧重排」。如果实现退化成逐个 Task 加载 + 逐个 update，
 * 功能测试依然全绿，只有规模上来才会暴露——那正是 M2 门禁要卡的东西。
 *
 * <p>数据形态：顶级 A、B 两个节点；A 下有 3 个二级，其中被移动的子树根是 A 的第 1 个二级，
 * 它带 31 个三级、每个三级 31 个四级，合计 993 节点。
 */
class TaskMovePerfIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();

    private static final int L3 = 31;
    private static final int L4 = 31;
    private static final long BUDGET_MS = 2_000L;

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MyBatisTaskRepository repo;
    private TaskStructureService service;
    private Long movedRootPk;
    private Long targetParentPk;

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
        try (InputStream in = TaskMovePerfIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        cfg.addMapper(PlanMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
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
                    + " VALUES (1, 'P-MOVE', '移动性能计划', 'B-1',"
                    + " '2026-12-13T00:00:00Z', '2026-12-14T00:00:00Z', 1, 'DRAFT', 0, 0)");
            }
            seed(c);
        }
        // autoCommit：这里量的是服务耗时本身，不掺入显式提交开销
        session = factory.openSession(true);
        repo = new MyBatisTaskRepository(session.getMapper(TaskMapper.class));
        service = new TaskStructureService(repo,
            new MyBatisPlanRepository(session.getMapper(PlanMapper.class)),
            new HierarchyValidator(repo), new WbsOrchestrator(repo),
            new EditLockService(new InMemoryEditLockStore(), repo));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    @DisplayName("993 节点子树跨父移动 < 2s，且整棵子树前缀全部改写")
    void moveThousandNodeSubtree() {
        long begin = System.nanoTime();
        TaskStructureService.TaskMoved moved =
            service.move(movedRootPk, new MoveTaskCommand(targetParentPk, 1, 0));
        long costMs = (System.nanoTime() - begin) / 1_000_000L;

        System.out.println("[T-S1-12] 993 节点子树跨父移动耗时 " + costMs + "ms，受影响节点 "
            + moved.affectedTaskCount());

        // 正确性先于性能：前缀没级联改，快也没用
        assertThat(moved.wbsCode()).isEqualTo("2.1");
        assertThat(countByPrefix("2.1")).isEqualTo(993);
        // 旧父下只剩被紧凑上来的兄弟（原 1.2 换成 1.1），不是残留的旧子树
        assertThat(countByPrefix("1.1")).isEqualTo(1);
        assertThat(nameOf("1.1")).isEqualTo("任务1.2");
        assertThat(countByPrefix("1.2")).isEqualTo(1);

        assertThat(costMs)
            .as("M2 门禁：1000 节点跨父移动应 <2s，实测 %dms", costMs)
            .isLessThan(BUDGET_MS);
    }

    private String nameOf(String wbs) {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             PreparedStatement ps = c.prepareStatement(
                 "SELECT name FROM task WHERE deleted_at IS NULL AND wbs_code = ?")) {
            ps.setString(1, wbs);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private int countByPrefix(String prefix) {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             PreparedStatement ps = c.prepareStatement(
                 "SELECT count(1) FROM task WHERE deleted_at IS NULL"
                     + " AND (wbs_code = ? OR wbs_code LIKE ? || '.%')")) {
            ps.setString(1, prefix);
            ps.setString(2, prefix);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------

    private void seed(Connection c) throws Exception {
        String sql = "INSERT INTO task (task_id, plan_id, parent_id, wbs_code, sort_no, level,"
            + " is_summary, name, duration_minutes, created_by, updated_by)"
            + " VALUES (?, 1, ?, ?, ?, ?, ?, ?, 60, 0, 0)";
        long seq = 0;
        try (PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            long a = insert(ps, ++seq, null, "1", 1, 1, true);
            long b = insert(ps, ++seq, null, "2", 2, 1, true);
            targetParentPk = b;
            // A 下三个子节点：第 1 个是要被整体挪走的子树根
            long moved = insert(ps, ++seq, a, "1.1", 1, 2, true);
            movedRootPk = moved;
            insert(ps, ++seq, a, "1.2", 2, 2, false);
            insert(ps, ++seq, a, "1.3", 3, 2, false);
            // 被移动子树：31 个三级 × 每个 31 个四级 = 1 + 31 + 961 = 993 节点
            for (int j = 1; j <= L3; j++) {
                String w3 = "1.1." + j;
                long l3 = insert(ps, ++seq, moved, w3, j, 3, true);
                for (int k = 1; k <= L4; k++) {
                    insert(ps, ++seq, l3, w3 + "." + k, k, 4, false);
                }
            }
            // 目标父 B 下先放一个孩子，确保重排不是空跑
            insert(ps, ++seq, b, "2.1", 1, 2, false);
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
        ps.executeUpdate();
        try (ResultSet keys = ps.getGeneratedKeys()) {
            keys.next();
            return keys.getLong(1);
        }
    }
}
