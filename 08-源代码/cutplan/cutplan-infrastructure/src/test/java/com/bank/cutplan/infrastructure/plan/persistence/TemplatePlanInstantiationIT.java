package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.application.plan.InstantiationPorts;
import com.bank.cutplan.application.plan.PlanTemplateInstantiationService;
import com.bank.cutplan.application.plan.TemplatePlanCreationService;
import com.bank.cutplan.infrastructure.meta.persistence.CustomFieldMapper;
import com.bank.cutplan.infrastructure.meta.persistence.MyBatisCustomFieldRepository;
import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import com.bank.cutplan.infrastructure.task.persistence.DependencyMapper;
import com.bank.cutplan.infrastructure.task.persistence.MyBatisDependencyRepository;
import com.bank.cutplan.infrastructure.task.persistence.MyBatisTaskRepository;
import com.bank.cutplan.infrastructure.task.persistence.TaskIdMapper;
import com.bank.cutplan.infrastructure.task.persistence.TaskMapper;
import com.bank.cutplan.meta.domain.model.CustomFieldValidation;
import com.bank.cutplan.meta.domain.repository.CustomFieldRepository;
import com.bank.cutplan.plan.domain.PlanTemplate;
import com.bank.cutplan.plan.domain.TemplateStructure;
import com.bank.cutplan.plan.domain.TemplateStructureCodec;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.plan.domain.repository.PlanTemplateRepository;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import com.bank.cutplan.task.domain.service.TaskIdGenerator;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 模板实例化整链真库集成测试（S-20b3b2b3d，跑真实 PostgreSQL）。
 *
 * <p>前三片的用例都是「单段 + 假仓储」：每段各自对上假实现时是绿的，
 * 但没人验过「八张 Mapper 挂在同一个会话里，三段连起来落进真库会是什么样」。
 * 这里就用同一个 {@link SqlSession} 装配 8 个 Mapper、7 个仓储、Jackson 编解码与
 * DB 序列取号器，跑 {@link TemplatePlanCreationService}，再直接查库核六张表。
 *
 * <p>钉三件事：
 * <ol>
 *   <li>六张表都真写进去了：plan（calendar_id 已回写非 0）、plan_calendar、task（父子/WBS/摘要/里程碑）、
 *       dependency（两端是新任务主键）、plan_member、meta_custom_field；</li>
 *   <li>整链在<b>同一事务</b>：会话回滚后六张表一行不剩（若哪段偷偷自提交，这里会看到残留）；</li>
 *   <li>任务编号来自 DB 序列且两次实例化互不复用（模板 ref 绝不当新 task_id）。</li>
 * </ol>
 *
 * <p>注：裸 {@code SqlSession} 不走 Spring 事务代理，三段上的 {@code @Transactional}
 * 在此不生效——事务边界由测试用 {@code openSession(false)} + {@code commit/rollback} 显式给出，
 * 这也正是「整链一个事务」要验的东西。
 */
class TemplatePlanInstantiationIT {

    private static final String URL = PostgresTestSupport.url();
    private static final String USER = PostgresTestSupport.username();
    private static final String PASSWORD = PostgresTestSupport.password();

    private static SqlSessionFactory factory;
    private static TemplateStructureCodec codec;

    private SqlSession session;
    private TemplatePlanCreationService creationService;
    private PlanTemplateRepository templateRepo;

    @BeforeAll
    static void initSchema() {
        PostgresTestSupport.migrate();
        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver", URL, USER, PASSWORD);
        Configuration cfg = new Configuration(
            new Environment("it", new JdbcTransactionFactory(), ds));
        cfg.setMapUnderscoreToCamelCase(true);
        try (InputStream in = TemplatePlanInstantiationIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        cfg.addMapper(PlanTemplateMapper.class);
        cfg.addMapper(PlanMapper.class);
        cfg.addMapper(PlanCalendarMapper.class);
        cfg.addMapper(PlanMemberMapper.class);
        cfg.addMapper(DependencyMapper.class);
        cfg.addMapper(CustomFieldMapper.class);
        cfg.addMapper(TaskIdMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
        codec = new JacksonTemplateStructureCodec();
    }

    @BeforeEach
    void setUp() throws Exception {
        exec("TRUNCATE TABLE task, dependency, plan_calendar, plan_member,"
            + " meta_custom_field, plan_template, plan RESTART IDENTITY CASCADE");
        session = factory.openSession(false);
        TaskRepository taskRepo = new MyBatisTaskRepository(session.getMapper(TaskMapper.class));
        TaskIdMapper idMapper = session.getMapper(TaskIdMapper.class);
        TaskIdGenerator idGenerator = new TaskIdGenerator(new TaskIdMapper.SequenceRepo(idMapper),
            new TaskIdMapper.VoidRepo(idMapper), taskRepo);
        PlanRepository planRepo = new MyBatisPlanRepository(session.getMapper(PlanMapper.class));
        PlanCalendarRepository calRepo =
            new MyBatisPlanCalendarRepository(session.getMapper(PlanCalendarMapper.class));
        DependencyRepository depRepo =
            new MyBatisDependencyRepository(session.getMapper(DependencyMapper.class));
        PlanMemberRepository memRepo =
            new MyBatisPlanMemberRepository(session.getMapper(PlanMemberMapper.class));
        CustomFieldRepository fieldRepo =
            new MyBatisCustomFieldRepository(session.getMapper(CustomFieldMapper.class));
        templateRepo = new MyBatisPlanTemplateRepository(
            session.getMapper(PlanTemplateMapper.class));
        PlanTemplateInstantiationService instantiation = new PlanTemplateInstantiationService(
            templateRepo, codec, planRepo, calRepo, taskRepo, idGenerator,
            new InstantiationPorts(depRepo, memRepo, fieldRepo));
        creationService = new TemplatePlanCreationService(instantiation);
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.rollback();
            session.close();
        }
    }

    @Test
    @DisplayName("整链实例化：六张表都落库，plan.calendar_id 已回写非 0")
    void wholeChainLandsIntoSixTables() throws Exception {
        seedTemplate();
        TemplatePlanCreationService.CreationResult result = creationService.instantiate(
            "TPL-CUTOVER", "PLAN-IT-001", "某行投产计划", "B2027-01", window(), 9L);
        session.commit();

        assertThat(result.taskCount()).isEqualTo(4);
        assertThat(count("SELECT count(1) FROM plan")).isEqualTo(1);
        assertThat(count("SELECT count(1) FROM plan_template")).isEqualTo(1);
        assertThat(scalar("SELECT plan_code FROM plan")).isEqualTo("PLAN-IT-001");
        assertThat(scalar("SELECT batch_no FROM plan")).isEqualTo("B2027-01");
        assertThat(count("SELECT count(1) FROM plan WHERE calendar_id = 0")).isZero();
        assertThat(count("SELECT count(1) FROM plan WHERE calendar_id = " + result.calendarId()))
            .isEqualTo(1);
        assertThat(result.calendarId()).isPositive();
        assertThat(result.templateVersion()).isEqualTo(1);

        // 默认日历按骨架规则重建，节假日不复制（骨架里本来就没有）
        assertThat(scalar("SELECT cal_name FROM plan_calendar WHERE id = " + result.calendarId()))
            .isEqualTo("标准工作日历");
        assertThat(count("SELECT count(1) FROM plan_calendar WHERE id = " + result.calendarId()
            + " AND day_minutes = 480 AND work_week = '{1,2,3,4,5}'"
            + " AND jsonb_array_length(work_periods) = 2")).isEqualTo(1);

        // 任务树：4 条，父子关系按 ref 翻译成新主键，WBS 紧凑重排
        assertThat(count("SELECT count(1) FROM task")).isEqualTo(4);
        assertThat(scalar("SELECT wbs_code FROM task WHERE name = '投产总计划'")).isEqualTo("1");
        assertThat(scalar("SELECT wbs_code FROM task WHERE name = '切换准备'")).isEqualTo("1.1");
        assertThat(scalar("SELECT wbs_code FROM task WHERE name = '系统切换'")).isEqualTo("1.2");
        assertThat(scalar("SELECT wbs_code FROM task WHERE name = '切换完成'")).isEqualTo("1.2.1");
        assertThat(count("SELECT count(1) FROM task WHERE is_summary")).isEqualTo(2);
        assertThat(count("SELECT count(1) FROM task WHERE is_milestone")).isEqualTo(1);
        assertThat(count("SELECT count(1) FROM task WHERE calendar_id = 0 OR calendar_id IS NULL"))
            .isZero();
        assertThat(count("SELECT count(1) FROM task WHERE parent_id IS NULL")).isEqualTo(1);
        assertThat(count("SELECT count(1) FROM task c JOIN task p ON c.parent_id = p.id"
            + " WHERE c.name = '系统切换' AND p.name = '投产总计划'")).isEqualTo(1);

        // 依赖边两端必须是新任务主键（不是模板 ref，也不是别的计划）
        assertThat(count("SELECT count(1) FROM dependency")).isEqualTo(1);
        assertThat(count("SELECT count(1) FROM dependency d"
            + " JOIN task p ON d.predecessor_id = p.id"
            + " JOIN task s ON d.successor_id = s.id"
            + " WHERE p.name = '切换准备' AND s.name = '系统切换'"
            + " AND d.dep_type = 'FS' AND d.lag_minutes = 60 AND d.plan_id = " + result.planPk()))
            .isEqualTo(1);

        // 成员与自定义字段定义挂在新计划下（G-88-1：只落调用者 9 一名 OWNER，模板原成员 1001 不拷）
        assertThat(count("SELECT count(1) FROM plan_member WHERE plan_id = " + result.planPk()
            + " AND user_id = 9 AND role = 'OWNER'")).isEqualTo(1);
        assertThat(count("SELECT count(1) FROM plan_member WHERE plan_id = " + result.planPk()))
            .isEqualTo(1);
        assertThat(count("SELECT count(1) FROM plan_member WHERE plan_id = " + result.planPk()
            + " AND user_id = 1001")).isEqualTo(0);
        // G-89-1（S-107）：模板成员（含调用者本人）的 dataScope 一律不继承，落 NULL
        assertThat(count("SELECT count(1) FROM plan_member WHERE plan_id = " + result.planPk()
            + " AND data_scope IS NULL")).isEqualTo(1);
        assertThat(count("SELECT count(1) FROM meta_custom_field WHERE plan_id = "
            + result.planPk() + " AND field_key = 'cut_owner' AND field_type = 'TEXT'"))
            .isEqualTo(1);

        // 排程：时间只来自新窗口（非空、且整个窗口落在新计划的投产窗口内）
        assertThat(count("SELECT count(1) FROM task WHERE name = '切换准备'"
            + " AND plan_start IS NOT NULL AND plan_finish IS NOT NULL"
            + " AND plan_start >= '2027-01-04T00:00:00Z'"
            + " AND plan_finish <= '2027-01-20T16:00:00Z'")).isEqualTo(1);
        // 摘要任务的工期由子任务聚合，模板不直接给（落库时不该写死 480）
        assertThat(count("SELECT count(1) FROM task WHERE name = '投产总计划'"
            + " AND duration_minutes = 0")).isEqualTo(1);
    }

    @Test
    @DisplayName("整链同事务：会话回滚后六张表一行不剩")
    void rollbackLeavesNothingBehind() throws Exception {
        seedTemplate();
        creationService.instantiate("TPL-CUTOVER", "PLAN-IT-002", "回滚计划", "B2027-02",
            window(), 9L);
        // 提交前先确认会话里确实已经写了（否则「回滚后为空」是因为压根没写，测试等于空转）
        assertThat(countInSession("SELECT count(1) FROM task")).isEqualTo(4);
        assertThat(countInSession("SELECT count(1) FROM dependency")).isEqualTo(1);
        // G-88-1：只落调用者 9 一名 OWNER（模板骨架里的 1001 不再拷入）
        assertThat(countInSession("SELECT count(1) FROM plan_member")).isEqualTo(1);
        assertThat(countInSession("SELECT count(1) FROM meta_custom_field")).isEqualTo(1);
        session.rollback();

        assertThat(count("SELECT count(1) FROM plan")).isZero();
        assertThat(count("SELECT count(1) FROM plan_calendar")).isZero();
        assertThat(count("SELECT count(1) FROM task")).isZero();
        assertThat(count("SELECT count(1) FROM dependency")).isZero();
        assertThat(count("SELECT count(1) FROM plan_member")).isZero();
        assertThat(count("SELECT count(1) FROM meta_custom_field")).isZero();
    }

    @Test
    @DisplayName("两次实例化：任务编号来自 DB 序列，互不复用也不等于模板 ref")
    void twoInstantiationsNeverReuseTaskIds() throws Exception {
        seedTemplate();
        creationService.instantiate("TPL-CUTOVER", "PLAN-IT-003", "计划甲", "B2027-03",
            window(), 9L);
        creationService.instantiate("TPL-CUTOVER", "PLAN-IT-004", "计划乙", "B2027-04",
            window(), 9L);
        session.commit();

        assertThat(count("SELECT count(1) FROM plan")).isEqualTo(2);
        assertThat(count("SELECT count(1) FROM task")).isEqualTo(8);
        assertThat(count("SELECT count(DISTINCT task_id) FROM task")).isEqualTo(8);
        assertThat(count("SELECT count(DISTINCT plan_id) FROM task")).isEqualTo(2);
        assertThat(count("SELECT count(1) FROM task WHERE task_id IN ('R1','R1a','R1b','R1c')"))
            .isZero();
        // 两个计划各自一本日历，不共用
        assertThat(count("SELECT count(DISTINCT calendar_id) FROM task")).isEqualTo(2);
        assertThat(count("SELECT count(DISTINCT calendar_id) FROM plan")).isEqualTo(2);
    }

    private void seedTemplate() {
        String json = codec.write(structure());
        templateRepo.insert(PlanTemplate.create("TPL-CUTOVER", "标准割接模板", json, null), 7L);
    }

    private static TimeRange window() {
        return TimeRange.of(Instant.parse("2027-01-04T00:00:00Z"),
            Instant.parse("2027-01-20T16:00:00Z"));
    }

    private static TemplateStructure structure() {
        TemplateStructure s = new TemplateStructure();
        s.schemaVersion = TemplateStructure.SCHEMA_VERSION;
        s.tasks = new ArrayList<>();
        s.tasks.add(node("R1", null, "投产总计划", 0, false, 1));
        s.tasks.add(node("R1a", "R1", "切换准备", 480, false, 1));
        s.tasks.add(node("R1b", "R1", "系统切换", 240, false, 2));
        s.tasks.add(node("R1c", "R1b", "切换完成", 0, true, 1));

        TemplateStructure.TemplateDependency dep = new TemplateStructure.TemplateDependency();
        dep.fromRef = "R1a";
        dep.toRef = "R1b";
        dep.depType = "FS";
        dep.lagMinutes = 60;
        s.dependencies = new ArrayList<>(List.of(dep));

        TemplateStructure.TemplateCalendar c = new TemplateStructure.TemplateCalendar();
        c.calName = "标准工作日历";
        c.dayMinutes = 480;
        c.workWeek = List.of(1, 2, 3, 4, 5);
        c.periods = List.of("08:30-12:00", "13:30-17:30");
        s.calendar = c;

        TemplateStructure.TemplateMember m = new TemplateStructure.TemplateMember();
        m.userId = 1001L;
        m.role = "OWNER";
        m.dataScope = "全行";
        // 另一行故意写成调用者本人（9）+ 旧范围串：G-89-1 下也不能把该串带进新计划
        TemplateStructure.TemplateMember self = new TemplateStructure.TemplateMember();
        self.userId = 9L;
        self.role = "OWNER";
        self.dataScope = "全行";
        s.members = new ArrayList<>(List.of(m, self));

        TemplateStructure.TemplateField f = new TemplateStructure.TemplateField();
        f.fieldKey = "cut_owner";
        f.fieldName = "切换负责人";
        f.fieldType = "TEXT";
        f.validation = CustomFieldValidation.NONE;
        f.sortNo = 1;
        s.fields = new ArrayList<>(List.of(f));
        return s;
    }

    private static TemplateStructure.TemplateTask node(String ref, String parentRef, String name,
                                                      int minutes, boolean milestone,
                                                      int sortNo) {
        TemplateStructure.TemplateTask t = new TemplateStructure.TemplateTask();
        t.ref = ref;
        t.parentRef = parentRef;
        t.name = name;
        t.durationMinutes = minutes;
        t.milestone = milestone;
        t.sortNo = sortNo;
        return t;
    }

    private static void exec(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    private static long count(String sql) throws Exception {
        return Long.parseLong(scalar(sql));
    }

    private static String scalar(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            if (!rs.next()) {
                throw new IllegalStateException("查询无结果：" + sql);
            }
            return rs.getString(1);
        }
    }

    /** 在测试自己的未提交会话里查（JDBC 另开连接看不到未提交写入）。 */
    private long countInSession(String sql) throws Exception {
        try (Statement st = session.getConnection().createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
