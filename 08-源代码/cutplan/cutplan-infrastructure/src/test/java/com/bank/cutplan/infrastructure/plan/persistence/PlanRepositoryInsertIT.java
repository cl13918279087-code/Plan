package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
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
 * 计划创建端口的真库集成测试（S-20b3a，跑真实 PostgreSQL）。
 *
 * <p>套用模板建计划是「先建计划行、再挂任务/日历/成员」的第一跳：计划行没落对，
 * 后面的编号与时间推算全挂在错的主键上。这里钉三件事：
 * <ol>
 *   <li>插入后主键回填到聚合根，且读回来各列与写入一致（含 DRAFT 状态与 version 0）；</li>
 *   <li>计划编号全局唯一（含已软删行）：撞号必须炸，不能悄悄建出第二个同编号计划；</li>
 *   <li>软删计划的编号仍被占用——这是「编号永不复用」口径的落库表现。</li>
 * </ol>
 *
 * <p>注：真实 Spring 环境下 {@code DuplicateKeyException} 由 MyBatis-Spring 翻译；
 * 本测试用裸 {@code SqlSessionFactory}，撞号抛的是 MyBatis 的 {@code PersistenceException}，
 * 断言只验「撞了且原因是 uk_plan_code」。
 */
class PlanRepositoryInsertIT {

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MyBatisPlanRepository repo;

    @BeforeAll
    static void initSchema() {
        PostgresTestSupport.migrate();
        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver",
            PostgresTestSupport.url(), PostgresTestSupport.username(),
            PostgresTestSupport.password());
        Configuration cfg = new Configuration(
            new Environment("it", new JdbcTransactionFactory(), ds));
        cfg.setMapUnderscoreToCamelCase(true);
        cfg.addMapper(PlanMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        exec("TRUNCATE TABLE plan RESTART IDENTITY CASCADE");
        session = factory.openSession(true);
        repo = new MyBatisPlanRepository(session.getMapper(PlanMapper.class));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    @DisplayName("插入后主键回填并读回一致：新计划一律 DRAFT、version 0、remark 可空")
    void insertBackfillsIdAndReadsBack() {
        Plan plan = newPlan("P-TPL-01", "套用模板生成");
        plan.changeRemark("由模板 TPL-A 实例化");

        long id = repo.insert(plan, 1001L);

        assertThat(id).isPositive();
        assertThat(plan.id()).isEqualTo(id);
        Plan saved = repo.findById(id).orElseThrow();
        assertThat(saved.planCode()).isEqualTo("P-TPL-01");
        assertThat(saved.planName()).isEqualTo("套用模板生成");
        assertThat(saved.batchNo()).isEqualTo("B-8");
        assertThat(saved.calendarId()).isEqualTo(1L);
        assertThat(saved.status()).isEqualTo(PlanStatus.DRAFT);
        assertThat(saved.planVersion()).isZero();
        assertThat(saved.remark()).isEqualTo("由模板 TPL-A 实例化");
    }

    @Test
    @DisplayName("计划编号撞号必须炸：uk_plan_code 兜底，不会建出第二个同编号计划")
    void duplicatePlanCodeIsRejected() {
        repo.insert(newPlan("P-DUP", "第一个"), 1001L);

        Throwable thrown = catchThrowable(() -> repo.insert(newPlan("P-DUP", "第二个"), 1001L));

        assertThat(thrown).isNotNull();
        assertThat(rootMessage(thrown)).contains("uk_plan_code");
    }

    @Test
    @DisplayName("已软删计划的编号仍被占用：套用模板时换号必须避开历史编号")
    void softDeletedPlanCodeStaysOccupied() throws Exception {
        long id = repo.insert(newPlan("P-DEL", "建完就删"), 1001L);
        exec("UPDATE plan SET deleted_at = now() WHERE id = " + id);

        Throwable thrown = catchThrowable(() -> repo.insert(newPlan("P-DEL", "复用编号"), 1001L));

        assertThat(thrown).isNotNull();
        assertThat(rootMessage(thrown)).contains("uk_plan_code");
    }

    private static Plan newPlan(String code, String name) {
        return Plan.create(code, name, "B-8",
            TimeRange.of(Instant.parse("2027-01-10T00:00:00Z"),
                Instant.parse("2027-01-11T00:00:00Z")), 1L);
    }

    private static String rootMessage(Throwable thrown) {
        Throwable cur = thrown;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return String.valueOf(cur.getMessage());
    }

    private static void exec(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }
}
