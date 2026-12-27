package com.bank.cutplan.infrastructure.task.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.query.TaskGroup;
import com.bank.cutplan.task.domain.query.TaskQueryCriteria;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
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
 * 10 万行计划下列表筛选/排序/分页/分组小计的性能用例（S-06d4，需求 4.17.1~4.17.3）。
 *
 * <p><b>只测不改生产代码。</b>本文件不新增任何生产代码，它回答的是实施计划里那句验收口径：
 * 「10 万行下筛选 P95 ≤ 1.5s」。
 *
 * <p><b>为什么必须打真库并用 generate_series 造数。</b>这里的风险全在「数据量上去以后
 * 优化器选不选索引」——用内存假仓储或以小数据量跑，退化永远测不出来；而 S-06 的
 * 五条索引一旦写错（漏 sort_no 尾列、写成非部分索引），表现就是取几万行再 Sort，
 * 单条 P95 从 10ms 涨到 2s 而结果仍正确，属于最典型的静默退化。
 *
 * <p><b>口径。</b>每个场景先 3 次预热（首次会含解析/计划缓存），再取 20 次样本，
 * P95 取第 19 个最小样本（升序下标 18，样本 20 个时即次大值，避免单个抖动样本误判）。
 * 阈值 1500ms 是计划验收值，本机实测远低于它，故正常情况不会偶发失败。
 */
class TaskQueryPerformanceIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();

    /** 10 万行：实施计划里点名的量级。 */
    private static final int ROWS = 100_000;

    /** P95 阈值（毫秒）：实施计划 §S-06 验收口径。 */
    private static final long P95_LIMIT_MS = 1500L;

    private static final Instant BASE = Instant.parse("2026-12-20T00:00:00Z");

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MyBatisTaskQueryPort queryPort;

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
        try (InputStream in = TaskQueryPerformanceIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    /** 造数：直接走 SQL，逐条走领域对象会有 10 万次事件与校验，慢到不可接受。 */
    private void seed() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("TRUNCATE task CASCADE");
            st.execute("DELETE FROM plan_calendar");
            st.execute("DELETE FROM plan_member");
            st.execute("DELETE FROM plan");
            // 不删 audit_log：该表有 append-only 规则，有人写过审计后 DELETE 会直接报错
            // （单跑本类碰不到，全量 verify 时前面的 IT 已写入审计才暴露）；
            // dependency 由 TRUNCATE task CASCADE 一并清空，也不得重复删。
            st.execute("INSERT INTO plan (id, plan_code, plan_name, batch_no,"
                + " cutover_start, cutover_finish, calendar_id, status, created_by, updated_by)"
                + " VALUES (1, 'P-PERF', '10 万行性能计划', 'B-1',"
                + " '2026-12-20T00:00:00Z', '2027-12-20T00:00:00Z', 1, 'DRAFT', 0, 0)");
            // 分布刻意做成「有选择性但不过度倾斜」：状态 5 类、负责人 50 人、阶段 20 个，
            // 开始时间按行号分钟递增（跨度约 69 天）。全同值会让优化器选顺序扫描，测不出索引。
            st.execute("INSERT INTO task (id, task_id, plan_id, parent_id, wbs_code, sort_no,"
                + " level, name, stage_id, owner_id, status, progress, duration_minutes,"
                + " plan_start, plan_finish, is_milestone, time_locked, created_by, updated_by)"
                + " SELECT i, lpad(i::text, 6, '0'), 1, NULL, i::text, i, 1, '任务' || i,"
                + " ((i % 20) + 1),"
                + " CASE WHEN i % 7 = 0 THEN NULL ELSE (i % 50)::bigint END,"
                + " (ARRAY['NOT_STARTED','IN_PROGRESS','DONE','BLOCKED','CANCELLED'])[(i % 5) + 1],"
                + " (i % 101)::smallint, (60 + i % 480),"
                + " timestamptz '2026-12-20T00:00:00Z' + (i || ' minutes')::interval,"
                + " timestamptz '2026-12-20T00:00:00Z' + ((i + 60) || ' minutes')::interval,"
                + " false, false, 0, 0"
                + " FROM generate_series(1, " + ROWS + ") AS i");
            // 不 ANALYZE 时统计信息是空的，优化器会按默认选择率走顺序扫描——那是「没测」而不是「通过」
            st.execute("ANALYZE task");
        }
        session = factory.openSession();
        queryPort = new MyBatisTaskQueryPort(session.getMapper(TaskMapper.class));
    }

    @AfterEach
    void closeSession() {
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

    /** 3 次预热 + 20 次样本，返回 P95 毫秒。 */
    private long p95Ms(Supplier<Integer> call) {
        for (int i = 0; i < 3; i++) {
            call.get();
        }
        long[] samples = new long[20];
        for (int i = 0; i < samples.length; i++) {
            // 必须清 MyBatis 会话级本地缓存：不清时同一参数第二次起直接命中内存，
            // 实测全是 0ms——测的是缓存而不是数据库，静默把性能验成了假绿
            session.clearCache();
            long start = System.nanoTime();
            int rows = call.get();
            samples[i] = (System.nanoTime() - start) / 1_000_000L;
            assertThat(rows).as("预热/采样期间结果不能为空，否则测的是空查询").isPositive();
        }
        Arrays.sort(samples);
        return samples[18];
    }

    @Test
    @DisplayName("10 万行：默认首页、五种筛选、排序、总数与分组小计的 P95 都 ≤ 1.5s")
    void 十万行筛选分页性能() throws Exception {
        seed();

        TaskQueryCriteria.Page firstPage = new TaskQueryCriteria.Page(1, 20);
        List<String> results = new ArrayList<>();

        // 1) 默认首页（无筛选，沿用 level/sort_no 顺序）
        long plain = p95Ms(() -> queryPort.findPage(1L,
            new TaskQueryCriteria(null, null, firstPage)).size());
        results.add("默认首页 P95=" + plain + "ms");

        // 2) 状态筛选：最热的一种，必须落 idx_task_filter_status
        TaskQueryCriteria.Filters byStatus = new TaskQueryCriteria.Filters(
            List.of("IN_PROGRESS"), null, null, null, null, null, null, null);
        long status = p95Ms(() -> queryPort.findPage(1L,
            new TaskQueryCriteria(byStatus, null, firstPage)).size());
        results.add("状态筛选 P95=" + status + "ms");

        // 3) 负责人筛选：含 NULL 负责人（7 的倍数）的数据分布，筛选值 7 走 idx_task_filter_owner
        long owner = p95Ms(() -> queryPort.findPage(1L,
            new TaskQueryCriteria(TaskQueryCriteria.Filters.ofOwner(7L), null, firstPage)).size());
        results.add("负责人筛选 P95=" + owner + "ms");

        // 4) 阶段筛选
        TaskQueryCriteria.Filters byStage = new TaskQueryCriteria.Filters(
            List.of(), null, 3L, null, null, null, null, null);
        long stage = p95Ms(() -> queryPort.findPage(1L,
            new TaskQueryCriteria(byStage, null, firstPage)).size());
        results.add("阶段筛选 P95=" + stage + "ms");

        // 5) 时间区间 + 按开始时间排序（最容易退化成全量 Sort 的组合）
        TaskQueryCriteria.Filters window = new TaskQueryCriteria.Filters(
            List.of(), null, null, null, null, null,
            new TaskQueryCriteria.Range(BASE, BASE.plusSeconds(3_600)), null);
        List<TaskQueryCriteria.SortSpec> sortStart =
            List.of(new TaskQueryCriteria.SortSpec(TaskQueryCriteria.Field.START, false));
        long windowSorted = p95Ms(() -> queryPort.findPage(1L,
            new TaskQueryCriteria(window, sortStart, firstPage)).size());
        results.add("时间区间+时间排序 P95=" + windowSorted + "ms");

        // 6) 总数：与页分离，基数永远是 10 万，不能因分页缩小
        long count = p95Ms(() -> queryPort.countPage(1L,
            new TaskQueryCriteria(byStatus, null, firstPage)));
        long total = queryPort.countPage(1L, new TaskQueryCriteria(byStatus, null, firstPage));
        results.add("状态筛选 count P95=" + count + "ms（基数 " + total + "）");

        // 7) 分组小计：一次 GROUP BY 聚合 10 万行，与分页基数一致
        long group = p95Ms(() -> queryPort.groupBy(1L,
            new TaskQueryCriteria(byStatus, null, firstPage), TaskGroup.GroupBy.STAGE).size());
        results.add("分组小计 P95=" + group + "ms");

        assertThat(total).as("状态筛选基数应为 10 万/5 = 2 万").isEqualTo(ROWS / 5);
        assertThat(queryPort.findPage(1L, new TaskQueryCriteria(byStatus, null, firstPage)))
            .as("分页仍返回 20 行，没被筛选放大").hasSize(20);

        String detail = String.join("，", results);
        // 实测值随构建日志输出：本机基线要能被人看见，否则「P95 ≤ 1.5s」只是个断言没有数字
        System.out.println("[S-06d4] 10 万行实测 " + detail);
        assertThat(Math.max(Math.max(plain, status), Math.max(owner, stage)))
            .as("10 万行下首页/状态/负责人/阶段筛选 P95 必须 ≤ 1.5s：" + detail)
            .isLessThanOrEqualTo(P95_LIMIT_MS);
        assertThat(Math.max(windowSorted, count))
            .as("10 万行下时间区间排序与总数 P95 必须 ≤ 1.5s：" + detail)
            .isLessThanOrEqualTo(P95_LIMIT_MS);
        assertThat(group)
            .as("10 万行下分组小计 P95 必须 ≤ 1.5s：" + detail)
            .isLessThanOrEqualTo(P95_LIMIT_MS);
    }
}