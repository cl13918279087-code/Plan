package com.bank.cutplan.infrastructure.mq;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.messaging.domain.model.OutboxMessage;
import com.bank.cutplan.messaging.domain.repository.MessageTable;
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
 * 本地消息表集成测试（T-S4-09），跑真实 PostgreSQL。
 *
 * <p>核心要验的是只有真库才能确认的那条：<b>两个实例同时扫到同一批消息时不重复消费</b>
 * （设计 §8.5 / §8.8 并发场景验证矩阵）。这依赖 {@code FOR UPDATE SKIP LOCKED} 的
 * 真实行锁行为，用内存替身验不出来。
 */
class OutboxMapperIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();
    private static final String TOPIC = "CHANGESET_APPLIED";
    /**
     * 认领基准时间。
     *
     * <p>取「当前时间 + 1 秒」而不是固定时刻：{@code next_retry_at} 的默认值是数据库的
     * {@code now()}，固定基准一旦早于数据库时钟，认领就会一条都取不到，
     * 测试会以「查不到数据」这种看不懂的方式失败。
     */
    private static final Instant NOW = Instant.now().plusSeconds(1);

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MessageTable table;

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
        try (InputStream in = OutboxMapperIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        cfg.addMapper(OutboxMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DELETE FROM msg_outbox");
        }
        session = factory.openSession(true);
        table = new MyBatisMessageTable(session.getMapper(OutboxMapper.class));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    @DisplayName("入队后可被认领，jsonb 正文原样取回")
    void enqueueThenClaim() {
        long id = table.enqueue(TOPIC, "{\"changeSetId\":7,\"tasks\":[1,2]}");

        List<OutboxMessage> claimed = table.claimPending(NOW, 10);

        assertThat(claimed).hasSize(1);
        assertThat(claimed.get(0).id()).isEqualTo(id);
        assertThat(claimed.get(0).topic()).isEqualTo(TOPIC);
        assertThat(claimed.get(0).retryCount()).isZero();
        // jsonb 存取后会被 PG 重新排版（多空格），所以比内容不比字面量
        assertThat(claimed.get(0).payload()).contains("changeSetId").contains("7");
    }

    @Test
    @DisplayName("标记已发送后不再被认领")
    void sentMessageIsNotClaimedAgain() {
        long id = table.enqueue(TOPIC, "{}");

        assertThat(table.markSent(id)).isEqualTo(1);

        assertThat(table.claimPending(NOW, 10)).isEmpty();
        assertThat(table.countPending(NOW)).isZero();
    }

    @Test
    @DisplayName("改期后未到时间不认领，到期后可认领且重试次数已累加")
    void rescheduleDelaysNextClaim() {
        long id = table.enqueue(TOPIC, "{}");

        table.reschedule(id, 3, NOW.plusSeconds(30));

        assertThat(table.claimPending(NOW, 10)).isEmpty();
        List<OutboxMessage> later = table.claimPending(NOW.plusSeconds(31), 10);
        assertThat(later).hasSize(1);
        assertThat(later.get(0).retryCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("转失败终态后不再被认领")
    void failedMessageIsNotClaimedAgain() {
        long id = table.enqueue(TOPIC, "{}");

        assertThat(table.markFailed(id, 11)).isEqualTo(1);

        assertThat(table.claimPending(NOW, 10)).isEmpty();
    }

    @Test
    @DisplayName("两个实例同时扫同一批：不重复消费（FOR UPDATE SKIP LOCKED）")
    void twoInstancesDoNotConsumeSameMessage() {
        table.enqueue(TOPIC, "{\"n\":1}");
        table.enqueue(TOPIC, "{\"n\":2}");
        table.enqueue(TOPIC, "{\"n\":3}");

        // 实例 A：开事务认领前两条，行锁一直持有到提交
        SqlSession sessionA = factory.openSession(false);
        MessageTable tableA = new MyBatisMessageTable(sessionA.getMapper(OutboxMapper.class));
        List<OutboxMessage> claimedByA = tableA.claimPending(NOW, 2);

        // 实例 B：另一个连接、另一个事务，同时扫同一批
        SqlSession sessionB = factory.openSession(false);
        MessageTable tableB = new MyBatisMessageTable(sessionB.getMapper(OutboxMapper.class));
        List<OutboxMessage> claimedByB = tableB.claimPending(NOW, 2);

        assertThat(claimedByA).hasSize(2);
        assertThat(claimedByB).hasSize(1);
        // 两边拿到的消息 id 互不相交：没有一条被投递两次
        assertThat(claimedByA).extracting(OutboxMessage::id)
            .doesNotContainAnyElementsOf(claimedByB.stream().map(OutboxMessage::id).toList());

        sessionA.rollback();
        sessionB.rollback();
        sessionA.close();
        sessionB.close();
    }

    @Test
    @DisplayName("只认领已到重试时间的消息")
    void onlyDueMessagesAreClaimed() {
        table.enqueue(TOPIC, "{}");
        long future = table.enqueue(TOPIC, "{}");
        table.reschedule(future, 1, NOW.plusSeconds(300));

        assertThat(table.claimPending(NOW, 10)).hasSize(1);
        assertThat(table.countPending(NOW)).isEqualTo(1);
    }
}
