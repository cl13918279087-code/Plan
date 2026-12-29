package com.bank.cutplan.infrastructure.task.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.query.TaskGroup;
import com.bank.cutplan.task.domain.query.TaskQueryCriteria;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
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
 * 任务列表筛选/排序/分页的真库验证（S-06，需求 4.17.1~4.17.3）。
 *
 * <p>为什么必须打真库：筛选语义全在动态 SQL 里。内存假仓储按同一段条件写的，
 * 写错了（把 false 与 null 混成「不筛」、把区间写成开区间）测试会一起错。
 *
 * <p>本文件重点钉四类静默错误：
 * <ul>
 *   <li>布尔三态：{@code milestone=false} 与 {@code null}（不限）必须是不同结果集；</li>
 *   <li>总数与当前页分离：count 是全量基数，不是本页条数；</li>
 *   <li>等值时间下的翻页稳定：只有 plan_start 排序时靠 id 破平，否则重复/漏行；</li>
 *   <li>索引命中：状态筛选 + 默认顺序必须落到 idx_task_filter_status。</li>
 * </ul>
 */
class TaskPageQueryIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();

    /** 基准时刻：2026-12-20 00:00Z。 */
    private static final Instant BASE = Instant.parse("2026-12-20T00:00:00Z");

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MyBatisTaskRepository taskRepo;
    private MyBatisTaskQueryPort queryPort;
    private long planId;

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
        try (InputStream in = TaskPageQueryIT.class.getClassLoader()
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
                + " VALUES (1, 'P-PAGE', '列表分页测试', 'B-1',"
                + " '2026-12-20T00:00:00Z', '2026-12-21T00:00:00Z', 1, 'DRAFT', 0, 0)");
        }
        planId = 1L;
        session = factory.openSession();
        TaskMapper mapper = session.getMapper(TaskMapper.class);
        taskRepo = new MyBatisTaskRepository(mapper);
        queryPort = new MyBatisTaskQueryPort(mapper);
    }

    @AfterEach
    void tearDown() {
        // 只读事务握着 ACCESS SHARE 锁时不关会话，下一个用例的 TRUNCATE 会一直等锁
        if (session != null) {
            session.close();
        }
    }

    /**
     * 铺 12 条任务：sort_no 与编号同序，plan_start 按编号递增，
     * 其中 4 与 5 的开始时间相同（用来验证等值行的翻页稳定性）。
     */
    private void seedTwelve() {
        List<Task> tasks = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            Task t = Task.create(planId, TaskId.ofSequence(i), "任务" + i, null,
                WbsCode.of(String.valueOf(i)), i);
            long minute = i == 5 ? 4L : i;
            t.applySchedule(TimeRange.of(BASE.plusSeconds(minute * 60L),
                BASE.plusSeconds(minute * 60L + 600)), ChangeCause.CASCADE);
            if (i <= 6) {
                t.changeStage(10L);
            } else {
                t.changeStage(20L);
            }
            if (i % 2 == 0) {
                t.assignOwner(7L);
            }
            tasks.add(t);
        }
        taskRepo.saveAll(tasks);
        session.commit();
    }

    /** 直接改状态/锁定/里程碑/关键标记：领域方法带状态机与事件，铺数据不必绕那一圈。 */
    private void sql(String statement) throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute(statement);
        }
    }

    @Test
    @DisplayName("分组小计：分页不缩短基数、未填负人的桶不消失、加权进度按工期")
    void 分组小计() throws Exception {
        seedTwelve();
        TaskQueryCriteria paged = new TaskQueryCriteria(TaskQueryCriteria.Filters.none(), null,
            new TaskQueryCriteria.Page(1, 3));

        List<TaskGroup> byStage = queryPort.groupBy(planId, paged, TaskGroup.GroupBy.STAGE);
        assertThat(byStage).extracting(TaskGroup::key).containsExactly("10", "20");
        assertThat(byStage).extracting(TaskGroup::groupBy).containsOnly(TaskGroup.GroupBy.STAGE);
        assertThat(byStage.stream().mapToInt(TaskGroup::count).sum())
            .as("传了 size=3，但小计基数是筛选后全部 12 条，不是本页 3 条").isEqualTo(12);
        assertThat(queryPort.countPage(planId, paged)).as("与总数同基数").isEqualTo(12);

        List<TaskGroup> byOwner = queryPort.groupBy(planId, paged, TaskGroup.GroupBy.OWNER);
        assertThat(byOwner).as("owner_id IS NULL 是一个独立桶").hasSize(2);
        assertThat(byOwner).extracting(TaskGroup::key).containsExactly("7", null);
        assertThat(byOwner.get(1).count()).isEqualTo(6);

        sql("UPDATE task SET duration_minutes = 100, progress = 50 WHERE sort_no <= 6");
        sql("UPDATE task SET duration_minutes = 100, progress = 100 WHERE sort_no > 6");
        // 改数据走的是另一条连接，命中不了会话缓存的失效：不清缓存会读回上一次分组结果（工期 0）
        session.clearCache();
        List<TaskGroup> weighted = queryPort.groupBy(planId, TaskQueryCriteria.unpaged(),
            TaskGroup.GroupBy.STAGE);
        assertThat(weighted.get(0).durationSumMinutes()).isEqualTo(600L);
        assertThat(weighted.get(0).progressWeightedPct()).isEqualTo(50);
        assertThat(weighted.get(1).progressWeightedPct()).isEqualTo(100);

        sql("UPDATE task SET status = 'DONE' WHERE sort_no <= 4");
        session.clearCache();
        List<TaskGroup> byStatus = queryPort.groupBy(planId, TaskQueryCriteria.unpaged(),
            TaskGroup.GroupBy.STATUS);
        assertThat(byStatus).extracting(TaskGroup::key).containsExactly("NOT_STARTED", "DONE");
        assertThat(byStatus).extracting(TaskGroup::count).containsExactly(8, 4);

        sql("UPDATE task SET duration_minutes = 0");
        session.clearCache();
        List<TaskGroup> zero = queryPort.groupBy(planId, TaskQueryCriteria.unpaged(),
            TaskGroup.GroupBy.STAGE);
        assertThat(zero).extracting(TaskGroup::durationSumMinutes).containsOnly(0L);
        assertThat(zero).extracting(TaskGroup::progressWeightedPct)
            .as("Σ工期=0 时百分比无意义，定为 0（不能除零报错，也不能回落成算术平均）")
            .containsOnly(0);
    }

    @Test
    @DisplayName("分组小计：筛选条件同时作用于分组（不是全计划分组再筛选）")
    void 分组带筛选() {
        seedTwelve();
        TaskQueryCriteria.Filters onlyOwner7 = TaskQueryCriteria.Filters.ofOwner(7L);

        List<TaskGroup> out = queryPort.groupBy(planId,
            new TaskQueryCriteria(onlyOwner7, null, null), TaskGroup.GroupBy.STAGE);

        assertThat(out).as("只算负人=7 的 6 条，按阶段各 3 条（全计划分组会是 6/6）")
            .extracting(TaskGroup::key).containsExactly("10", "20");
        assertThat(out).extracting(TaskGroup::count).containsExactly(3, 3);
    }

    @Test
    @DisplayName("S-40 自定义字段分组：按列值分桶、空串与未填同归 null 桶、筛选同时生效、不存在的列键单桶而非空表")
    void 自定义字段分组() throws Exception {
        seedTwelve();
        String p = String.valueOf(planId);
        sql("INSERT INTO task_custom_value (task_pk, plan_id, values) SELECT id, plan_id,"
            + " '{\"cf_region\":\"华东\"}'::jsonb FROM task WHERE plan_id = " + p
            + " AND sort_no IN (1, 2, 3)");
        sql("INSERT INTO task_custom_value (task_pk, plan_id, values) SELECT id, plan_id,"
            + " '{\"cf_region\":\"华北\"}'::jsonb FROM task WHERE plan_id = " + p
            + " AND sort_no IN (4, 5)");
        sql("INSERT INTO task_custom_value (task_pk, plan_id, values) SELECT id, plan_id,"
            + " '{\"cf_region\":\"\"}'::jsonb FROM task WHERE plan_id = " + p
            + " AND sort_no = 6");
        session.clearCache();

        List<TaskGroup> out = queryPort.groupByCustom(planId, TaskQueryCriteria.unpaged(), "cf_region");

        assertThat(out).extracting(TaskGroup::key).as("未填/空串合一个 null 桶，否则会出两个「未设置」")
            .containsExactly(null, "华东", "华北");
        assertThat(out).extracting(TaskGroup::count).containsExactly(7, 3, 2);
        assertThat(out).extracting(TaskGroup::groupBy).containsOnly(TaskGroup.GroupBy.CUSTOM_FIELD);
        assertThat(out.stream().mapToInt(TaskGroup::count).sum()).as("基数与 total 同口径：全部 12 条")
            .isEqualTo(12);

        List<TaskGroup> filtered = queryPort.groupByCustom(planId,
            new TaskQueryCriteria(TaskQueryCriteria.Filters.ofOwner(7L), null, null), "cf_region");
        assertThat(filtered).as("负人=7 时：空串/未填 4 条，华东 1（sort 2），华北 1（sort 4）")
            .extracting(TaskGroup::count).containsExactly(4, 1, 1);

        List<TaskGroup> missing = queryPort.groupByCustom(planId, TaskQueryCriteria.unpaged(), "cf_nope");
        assertThat(missing).as("列键不存在时全部归 null 一个桶，而不是空表")
            .hasSize(1);
        assertThat(missing.get(0).count()).isEqualTo(12);
    }

    private static List<Long> pks(List<Task> tasks) {
        List<Long> out = new ArrayList<>();
        for (Task t : tasks) {
            out.add(t.id());
        }
        return out;
    }

    @Test
    @DisplayName("布尔筛选是三态：milestone=false 与不限是不同的结果集")
    void 布尔筛选三态() throws Exception {
        seedTwelve();
        sql("UPDATE task SET is_milestone = true WHERE sort_no IN (2, 6)");
        sql("UPDATE task SET time_locked = true WHERE sort_no IN (3)");
        sql("UPDATE task SET is_critical = true WHERE sort_no IN (1, 2)");

        TaskQueryCriteria.Filters milestones = new TaskQueryCriteria.Filters(
            List.of(), null, null, true, null, null, null, null);
        TaskQueryCriteria.Filters nonMilestones = new TaskQueryCriteria.Filters(
            List.of(), null, null, false, null, null, null, null);
        TaskQueryCriteria.Filters locked = new TaskQueryCriteria.Filters(
            List.of(), null, null, null, true, null, null, null);
        TaskQueryCriteria.Filters critical = new TaskQueryCriteria.Filters(
            List.of(), null, null, null, null, true, null, null);

        assertThat(queryPort.findPage(planId, new TaskQueryCriteria(milestones, null, null)))
            .as("只看里程碑").hasSize(2);
        assertThat(queryPort.findPage(planId, new TaskQueryCriteria(nonMilestones, null, null)))
            .as("只看非里程碑：写成 if(milestone) 时这里会返回全部 12 条")
            .hasSize(10);
        assertThat(queryPort.countPage(planId, new TaskQueryCriteria(nonMilestones, null, null)))
            .as("总数与页同口径").isEqualTo(10);
        assertThat(queryPort.findPage(planId, new TaskQueryCriteria(locked, null, null)))
            .hasSize(1);
        assertThat(queryPort.findPage(planId, new TaskQueryCriteria(critical, null, null)))
            .as("关键任务读 is_critical（S-01 派生列），不是内存算的时差").hasSize(2);
        assertThat(queryPort.findPage(planId, TaskQueryCriteria.unpaged()))
            .as("不限 = 全部").hasSize(12);
    }

    @Test
    @DisplayName("状态多选 + 阶段 + 负责人可叠加，时间区间含两端")
    void 条件叠加与闭区间() throws Exception {
        seedTwelve();
        sql("UPDATE task SET status = 'DONE' WHERE sort_no IN (1, 3, 7)");
        sql("UPDATE task SET status = 'IN_PROGRESS' WHERE sort_no IN (2, 8)");

        TaskQueryCriteria.Filters statuses = new TaskQueryCriteria.Filters(
            List.of("DONE", "IN_PROGRESS"), null, null, null, null, null, null, null);
        assertThat(queryPort.countPage(planId, new TaskQueryCriteria(statuses, null, null)))
            .isEqualTo(5);

        TaskQueryCriteria.Filters stageAndOwner = new TaskQueryCriteria.Filters(
            List.of(), 7L, 20L, null, null, null, null, null);
        // 阶段 20 = 7..12，其中偶数负责人 = 7 → 8, 10, 12
        assertThat(queryPort.findPage(planId, new TaskQueryCriteria(stageAndOwner, null, null)))
            .hasSize(3);

        Instant from = BASE.plusSeconds(3 * 60);
        Instant to = BASE.plusSeconds(6 * 60);
        TaskQueryCriteria.Filters window = new TaskQueryCriteria.Filters(
            List.of(), null, null, null, null, null,
            new TaskQueryCriteria.Range(from, to), null);
        // 起点含端点：任务 3(180s)、4(240s)、5(240s)、6(360s) 都落在 [180, 360]
        assertThat(queryPort.findPage(planId, new TaskQueryCriteria(window, null, null)))
            .as("闭区间：边界上的任务 3 与 6 不能漏").hasSize(4);

        TaskQueryCriteria.Filters none = new TaskQueryCriteria.Filters(
            List.of("NOT_A_STATUS"), null, null, null, null, null, null, null);
        assertThat(queryPort.countPage(planId, new TaskQueryCriteria(none, null, null)))
            .as("空结果集的总数是 0，不是 null 或页大小").isZero();
    }

    @Test
    @DisplayName("总数与当前页分离：size=5 时首页 5 条、总数仍是 12")
    void 总数与当前页分离() {
        seedTwelve();
        TaskQueryCriteria firstPage = new TaskQueryCriteria(null, null,
            new TaskQueryCriteria.Page(1, 5));
        TaskQueryCriteria secondPage = new TaskQueryCriteria(null, null,
            new TaskQueryCriteria.Page(2, 5));

        List<Task> page1 = queryPort.findPage(planId, firstPage);
        assertThat(page1).hasSize(5);
        assertThat(queryPort.countPage(planId, firstPage))
            .as("总数不能被 limit 截断——分组小计与分页控件都读它").isEqualTo(12);
        assertThat(pks(queryPort.findPage(planId, secondPage)))
            .as("第二页与第一页无交集").doesNotContainAnyElementsOf(pks(page1));
    }

    @Test
    @DisplayName("按开始时间翻页不重不漏（等值时间靠 id 破平）")
    void 按开始时间翻页稳定() {
        seedTwelve();
        List<TaskQueryCriteria.SortSpec> sort =
            List.of(new TaskQueryCriteria.SortSpec(TaskQueryCriteria.Field.START, false));

        List<Long> seen = new ArrayList<>();
        for (int page = 1; page <= 3; page++) {
            seen.addAll(pks(queryPort.findPage(planId,
                new TaskQueryCriteria(null, sort, new TaskQueryCriteria.Page(page, 5)))));
        }

        assertThat(seen).as("12 条任务按 5 条一页翻三页应恰好各出现一次")
            .hasSize(12).doesNotHaveDuplicates();
        List<Task> all = queryPort.findPage(planId, new TaskQueryCriteria(null, sort,
            TaskQueryCriteria.Page.unpaged()));
        assertThat(seen).as("翻页拼起来应与整表排序一致（顺序也要对）")
            .containsExactlyElementsOf(pks(all));
        assertThat(all.get(3).id()).as("任务 4 与 5 同刻，破平键 id 升序")
            .isLessThan(all.get(4).id());
    }

    @Test
    @DisplayName("不分页时沿用旧顺序：level, sort_no")
    void 不分页沿用旧顺序() {
        seedTwelve();
        List<Task> all = queryPort.findPage(planId, TaskQueryCriteria.unpaged());
        int[] expected = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12};
        for (int i = 0; i < expected.length; i++) {
            assertThat(all.get(i).sortNo()).isEqualTo(expected[i]);
        }
    }

    @Test
    @DisplayName("状态筛选 + 默认顺序走 idx_task_filter_status，不落盘排序")
    void 状态筛选命中索引() throws Exception {
        List<Task> tasks = new ArrayList<>();
        for (int i = 1; i <= 3000; i++) {
            Task t = Task.create(planId, TaskId.ofSequence(i), "批量" + i, null,
                WbsCode.of(String.valueOf(i)), i);
            tasks.add(t);
        }
        taskRepo.saveAll(tasks);
        session.commit();
        // 只留 30 条 TODO：全是 TODO 时索引选择性为 1，优化器会选顺序扫描，验不出索引
        sql("UPDATE task SET status = 'DONE' WHERE sort_no > 30");
        // 行数少了优化器一定选 seq scan（成本模型如此），所以先铺够量再 ANALYZE
        sql("ANALYZE task");

        String plan;
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                 "EXPLAIN SELECT id FROM task WHERE plan_id = 1 AND deleted_at IS NULL"
                     + " AND status IN ('TODO') ORDER BY level ASC, sort_no ASC, id ASC"
                     + " LIMIT 20 OFFSET 0")) {
            StringBuilder sb = new StringBuilder();
            while (rs.next()) {
                sb.append(rs.getString(1)).append('\n');
            }
            plan = sb.toString();
        }

        assertThat(plan)
            .as("没走索引说明筛选又回到「取全量再过滤」")
            .contains("idx_task_filter_status");
    }

    @Test
    @DisplayName("S-32a 关键词：名称/编号/WBS 不分大小写，跨页总数同口径，% 与 _ 是普通字符")
    void 关键词筛选() throws Exception {
        seedTwelve();
        // 任务1 同时是前缀：名称为「任务1」的匹配项应是 1、10、11、12 四条
        TaskQueryCriteria byName = TaskQueryCriteria.unpaged().withKeyword("任务1");
        TaskQueryCriteria firstPage = new TaskQueryCriteria(byName.filters(), null,
            new TaskQueryCriteria.Page(1, 2), byName.keyword());
        assertThat(queryPort.countPage(planId, firstPage))
            .as("总数必须是全量基数：只数本页的话跨页命中会永远显示 2 条")
            .isEqualTo(4);
        assertThat(queryPort.findPage(planId, firstPage)).hasSize(2);
        TaskQueryCriteria secondPage = new TaskQueryCriteria(byName.filters(), null,
            new TaskQueryCriteria.Page(2, 2), byName.keyword());
        assertThat(pks(queryPort.findPage(planId, secondPage)))
            .as("第二页仍是关键词命中项（不是全表的第二页）")
            .doesNotContainAnyElementsOf(pks(queryPort.findPage(planId, firstPage)));

        sql("UPDATE task SET task_id = '900001' WHERE sort_no = 3");
        sql("UPDATE task SET wbs_code = '99.1' WHERE sort_no = 4");
        assertThat(queryPort.findPage(planId,
            TaskQueryCriteria.unpaged().withKeyword("9000")))
            .as("编号也参与匹配")
            .hasSize(1);
        sql("UPDATE task SET name = 'PaymentGateway' WHERE sort_no = 5");
        assertThat(queryPort.countPage(planId,
            TaskQueryCriteria.unpaged().withKeyword("payment")))
            .as("名称不分大小写：lower() 漏了一边就会搜不到")
            .isEqualTo(1);
        assertThat(queryPort.findPage(planId,
            TaskQueryCriteria.unpaged().withKeyword("99.1")))
            .as("WBS 也参与匹配")
            .hasSize(1);

        sql("UPDATE task SET name = '回款100%完成' WHERE sort_no = 7");
        assertThat(queryPort.countPage(planId,
            TaskQueryCriteria.unpaged().withKeyword("%")))
            .as("LIKE 未转义时 '%' 会匹配全部 12 条——用户搜字面量却得到全表")
            .isEqualTo(1);
        assertThat(queryPort.countPage(planId,
            TaskQueryCriteria.unpaged().withKeyword("_")))
            .as("'_' 在 LIKE 里是任意单字会匹配全部 12 条；字面量下一条都不命中")
            .isZero();

        assertThat(queryPort.countPage(planId,
            TaskQueryCriteria.unpaged().withKeyword("  ")))
            .as("空白关键词等于不限")
            .isEqualTo(12);
    }

    @Test
    @DisplayName("S-36a 自定义字段筛选：按列值文本包含（不分大小写）、只给列键筛「有值」、跨页总数同口径")
    void 自定义字段筛选() throws Exception {
        seedTwelve();
        List<Long> ids = pks(queryPort.findPage(planId, TaskQueryCriteria.unpaged()));
        String[] values = {"{\"vendor\":\"华为\"}", "{\"vendor\":\"华三\"}",
            "{\"vendor\":\"HUAWEI\"}", "{\"vendor\":\"\"}",
            "{\"other\":\"华\"}"};
        for (int i = 0; i < values.length; i++) {
            sql("INSERT INTO task_custom_value (task_pk, plan_id, values) VALUES ("
                + ids.get(i) + ", " + planId + ", CAST('" + values[i] + "' AS jsonb))");
        }

        TaskQueryCriteria hit = TaskQueryCriteria.unpaged().withCustomField("vendor", "华");
        assertThat(pks(queryPort.findPage(planId, hit)))
            .as("文本包含、两条都命中；没有该列取值的任务不得混进来")
            .containsExactly(ids.get(0), ids.get(1));
        TaskQueryCriteria paged = new TaskQueryCriteria(hit.filters(), null,
            new TaskQueryCriteria.Page(1, 1), null, hit.customField());
        assertThat(queryPort.countPage(planId, paged))
            .as("总数必须是全量命中基数，不是本页条数")
            .isEqualTo(2);
        assertThat(queryPort.findPage(planId, paged)).hasSize(1);

        assertThat(queryPort.countPage(planId,
            TaskQueryCriteria.unpaged().withCustomField("vendor", "huawei")))
            .as("值匹配不分大小写，且值片段不参与 other 列")
            .isEqualTo(1);
        assertThat(queryPort.countPage(planId,
            TaskQueryCriteria.unpaged().withCustomField("vendor", null)))
            .as("只给列键=该列有非空值：空串不算有值")
            .isEqualTo(3);
        assertThat(queryPort.findPage(planId,
            TaskQueryCriteria.unpaged().withCustomField("no_such_key", "x")))
            .as("键不存在时返回空表而不是全表")
            .isEmpty();
        assertThat(queryPort.countPage(planId,
            TaskQueryCriteria.unpaged().withCustomField("other", "华")))
            .as("按列键区分：other 列的「华」不得被 vendor 筛选命中")
            .isEqualTo(1);
        assertThat(queryPort.groupBy(planId,
            TaskQueryCriteria.unpaged().withCustomField("vendor", "华"),
            TaskGroup.GroupBy.STAGE))
            .as("分组小计的基数必须与筛选同口径")
            .hasSize(1);
    }
}
