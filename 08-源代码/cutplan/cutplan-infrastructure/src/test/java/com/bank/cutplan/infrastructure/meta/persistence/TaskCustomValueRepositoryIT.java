package com.bank.cutplan.infrastructure.meta.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import com.bank.cutplan.meta.domain.repository.TaskCustomValueRepository;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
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
 * 任务自定义字段取值仓储集成测试（S-18c2），跑真实 PostgreSQL。
 *
 * <p>要真库才验得出的：{@code values} 是 jsonb（{@code CAST} 写入、{@code ::text} 读回）、
 * {@code ON CONFLICT (task_pk)} 第二次写是更新而不是撞主键、日期/数值读回类型不漂移。
 */
class TaskCustomValueRepositoryIT {

    private static final String URL = PostgresTestSupport.url();
    private static final String USER = PostgresTestSupport.username();
    private static final String PASSWORD = PostgresTestSupport.password();
    private static final long PLAN_ID = 990001L;
    private static final long TASK_PK = 990001L;

    private static SqlSessionFactory factory;

    private SqlSession session;
    private TaskCustomValueRepository repo;

    @BeforeAll
    static void initSchema() throws Exception {
        Flyway.configure()
            .dataSource(URL, USER, PASSWORD)
            .locations("classpath:db/migration")
            .baselineOnMigrate(true)
            .load()
            .migrate();

        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver", URL, USER, PASSWORD);
        Configuration cfg = new Configuration(
            new Environment("test", new JdbcTransactionFactory(), ds));
        cfg.addMapper(TaskCustomValueMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        cleanup();
        exec("INSERT INTO plan (id, plan_code, plan_name, batch_no, cutover_start, cutover_finish,"
            + " calendar_id, created_by, updated_by) VALUES (" + PLAN_ID + ", 'IT-CV-990001',"
            + " '取值仓储IT', 'B-IT', now(), now() + interval '1 day', 1, 1, 1)");
        exec("INSERT INTO task (id, task_id, plan_id, wbs_code, sort_no, level, name,"
            + " created_by, updated_by) VALUES (" + TASK_PK + ", '990001', " + PLAN_ID
            + ", '1', 1, 1, '取值IT任务', 1, 1)");
        session = factory.openSession(true);
        repo = new MyBatisTaskCustomValueRepository(session.getMapper(TaskCustomValueMapper.class));
    }

    @AfterEach
    void tearDown() throws Exception {
        if (session != null) {
            session.close();
        }
        cleanup();
    }

    private static void cleanup() throws Exception {
        exec("DELETE FROM task_custom_value WHERE task_pk = " + TASK_PK);
        exec("DELETE FROM task WHERE id = " + TASK_PK);
        exec("DELETE FROM plan WHERE id = " + PLAN_ID);
    }

    private static void exec(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    @Test
    @DisplayName("从未录入返回空表；写入后按 jsonb 读回，数值/日期类型不漂移")
    void roundTrip() {
        assertThat(repo.findByTask(TASK_PK)).isEmpty();

        Map<String, Object> values = new LinkedHashMap<>();
        values.put("amount", new BigDecimal("12.50"));
        values.put("day", LocalDate.of(2026, 12, 27));
        values.put("owner", "张三");
        repo.save(TASK_PK, PLAN_ID, values);

        Map<String, Object> read = repo.findByTask(TASK_PK);
        assertThat(new BigDecimal(read.get("amount").toString())).isEqualByComparingTo("12.50");
        assertThat(read.get("day")).isEqualTo("2026-12-27");
        assertThat(read.get("owner")).isEqualTo("张三");
    }

    @Test
    @DisplayName("第二次写走 ON CONFLICT 更新（不撞主键），空表写回 {} 仍有一行")
    void upsertOverwrites() {
        repo.save(TASK_PK, PLAN_ID, Map.of("a", "1"));
        repo.save(TASK_PK, PLAN_ID, Map.of("b", "2"));

        assertThat(repo.findByTask(TASK_PK)).containsOnlyKeys("b").containsEntry("b", "2");

        repo.save(TASK_PK, PLAN_ID, Map.of());
        assertThat(repo.findByTask(TASK_PK)).isEmpty();
        String text = session.selectOne(
            "com.bank.cutplan.infrastructure.meta.persistence.TaskCustomValueMapper.findValuesText",
            TASK_PK);
        assertThat(text).isEqualTo("{}");
    }

    @Test
    @DisplayName("库中为 json null 时读成空表；save(null) 写回 {} 不报错")
    void jsonNullAndNullMap() throws Exception {
        exec("INSERT INTO task_custom_value (task_pk, plan_id, values) VALUES (" + TASK_PK
            + ", " + PLAN_ID + ", 'null'::jsonb)");

        assertThat(repo.findByTask(TASK_PK)).isEmpty();
        repo.save(TASK_PK, PLAN_ID, null);
        assertThat(repo.findByTask(TASK_PK)).isEmpty();
    }
}