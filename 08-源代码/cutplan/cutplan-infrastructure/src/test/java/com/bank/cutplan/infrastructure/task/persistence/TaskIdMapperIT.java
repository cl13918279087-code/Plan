package com.bank.cutplan.infrastructure.task.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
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
 * 编号序列与作废表（T-S1-05 的持久化部分）。
 *
 * <p>编号是全系统唯一性的根：**宁可跳号，不可重号**。序列不是事务资源，
 * 事务回滚也不回退——这几条测试就是钉住这个取舍，谁改成「回滚时把号收回来」，
 * 立刻会因为重号炸在上面的用例里。
 *
 * <p>作废表是编号**不复用**的依据：任务删掉后它的号进作废表，再次生成编号时必须跳过。
 */
@DisplayName("TaskIdMapper")
class TaskIdMapperIT {

    private static SqlSessionFactory factory;

    private SqlSession session;
    private TaskIdMapper mapper;
    private TaskIdMapper.SequenceRepo sequence;
    private TaskIdMapper.VoidRepo voids;

    @BeforeAll
    static void initSchema() {
        PostgresTestSupport.migrate();
        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver",
            PostgresTestSupport.url(), PostgresTestSupport.username(),
            PostgresTestSupport.password());
        Configuration cfg = new Configuration(
            new Environment("it", new JdbcTransactionFactory(), ds));
        try (InputStream in = TaskIdMapperIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        cfg.addMapper(TaskIdMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement()) {
            st.execute("TRUNCATE TABLE task_id_void RESTART IDENTITY");
            st.execute("SELECT setval('task_id_seq_global', 1, false)");
        }
        session = factory.openSession(true);
        mapper = session.getMapper(TaskIdMapper.class);
        sequence = new TaskIdMapper.SequenceRepo(mapper);
        voids = new TaskIdMapper.VoidRepo(mapper);
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    @DisplayName("取号单调递增，currentValue 与最后一次取号一致")
    void nextValueIncrements() {
        long first = sequence.nextValue();
        long second = sequence.nextValue();

        assertThat(second).isEqualTo(first + 1);
        assertThat(sequence.currentValue()).isEqualTo(second);
    }

    @Test
    @DisplayName("手工指定取号段的 advisory lock 在真库可执行且在事务内持锁（S-101）")
    void lockAssignHoldsAdvisoryLockInTransaction() throws Exception {
        try (SqlSession tx = factory.openSession(false)) {
            assertThat(tx.getMapper(TaskIdMapper.class).lockAssign()).isEqualTo(1);
            try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
                PostgresTestSupport.username(), PostgresTestSupport.password());
                 Statement st = c.createStatement();
                 var rs = st.executeQuery("SELECT count(1) FROM pg_locks"
                     + " WHERE locktype = 'advisory' AND pid <> pg_backend_pid()")) {
                rs.next();
                assertThat(rs.getInt(1)).isGreaterThanOrEqualTo(1);
            }
            tx.rollback();
        }
    }

    @Test
    @DisplayName("同一会话内连取两个号必须不同（L-75：MyBatis 一级缓存会把第二次读成同一个号）")
    void twoCallsInSameSessionDiffer() {
        // 这条是重号事故的回归防线：一旦有人把 @Options(useCache=false) 去掉，
        // 同一事务里批量取号就会发出同一个号，落库时才撞唯一约束
        long a = sequence.nextValue();
        long b = sequence.nextValue();
        long c = sequence.nextValue();

        assertThat(a).isEqualTo(b - 1);
        assertThat(b).isEqualTo(c - 1);
    }

    @Test
    @DisplayName("同一会话内作废后立刻查：读到的是真实结果而不是缓存里的 0")
    void voidVisibleImmediately() {
        assertThat(voids.exists("000555")).isFalse();

        voids.insert("000555", 1L, 9L, "DELETED");

        // 若 countVoid 走缓存，这里仍是 false —— 「已作废」判断失效，编号会被复用
        assertThat(voids.exists("000555")).isTrue();
    }

    @Test
    @DisplayName("序号最多到 999999：序列到顶在端口层翻译成 E30102（409），不再落 500")
    void sequenceHasUpperBound() {
        mapper.resetTo(999_999L);

        assertThatThrownBy(() -> sequence.nextValue())
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30102);
    }

    @Test
    @DisplayName("currentValue 看 is_called：未调用的序列已发值是 0 而不是 last_value（S-102）")
    void currentValueHonoursIsCalled() throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement()) {
            st.execute("SELECT setval('task_id_seq_global', 1, false)");
        }

        // 未调用：下一个 nextval 就是 1，所以「已发值」是 0
        assertThat(sequence.currentValue()).isEqualTo(0L);
        assertThat(sequence.nextValue()).isEqualTo(1L);
        // 发出 1 之后才真变成 1
        assertThat(sequence.currentValue()).isEqualTo(1L);
    }

    @Test
    @DisplayName("resetTo 只给测试用：可以后退（构造边界场景的前提）")
    void resetCanGoBackwards() {
        sequence.resetTo(100L);
        assertThat(sequence.nextValue()).isEqualTo(101L);

        sequence.resetTo(10L);
        assertThat(sequence.nextValue()).isEqualTo(11L);
    }

    @Test
    @DisplayName("advanceTo 只前进不后退：批量导入沿用外部编号后，不能把已发的号再发一次")
    void advanceOnlyMovesForward() {
        sequence.resetTo(500L);

        // 目标比当前小：原地不动
        sequence.advanceTo(100L);
        assertThat(sequence.nextValue()).isEqualTo(501L);

        // 目标比当前大：推上去
        sequence.advanceTo(900L);
        assertThat(sequence.nextValue()).isEqualTo(901L);
    }

    @Test
    @DisplayName("作废：插入后 exists 为真；重复插入不报错也不重复写（ON CONFLICT DO NOTHING）")
    void voidInsertIsIdempotent() {
        assertThat(voids.exists("000123")).isFalse();

        voids.insert("000123", 1L, 9L, "DELETED");
        assertThat(voids.exists("000123")).isTrue();

        // 同号再作废一次：返回 0 行、不抛异常（重试与并发下都可能发生）
        mapper.insertVoid("GLOBAL", "000123", "DELETED", 9L);
        assertThat(voids.exists("000123")).isTrue();
        assertThat(distinctVoidRows("000123")).isEqualTo(1);
    }

    @Test
    @DisplayName("作废原因缺省：给 MANUAL_SKIP，不能写 null（列上有 NOT NULL 与取值检查）")
    void voidReasonDefaults() {
        voids.insert("000200", 1L, 9L, null);

        assertThat(voidReason("000200")).isEqualTo("MANUAL_SKIP");
    }

    @Test
    @DisplayName("作废原因只能取三种值：写别的由约束挡下（免得日后随手加字符串）")
    void voidReasonIsConstrained() {
        assertThatThrownBy(() -> mapper.insertVoid("GLOBAL", "000300", "随便写", 9L))
            .hasMessageContaining("ck_void_reason");
    }

    @Test
    @DisplayName("作废范围固定 GLOBAL：跨计划同号必须一样被挡住（DD-1 全系统唯一）")
    void voidScopeIsGlobal() {
        voids.insert("000400", 1L, 9L, "MIGRATED");

        // 直接按字面量查：即使调用方来自另一个计划，也命中同一条
        assertThat(mapper.countVoid("GLOBAL", "000400")).isEqualTo(1);
    }

    // ---------- 脚手架 ----------

    private int distinctVoidRows(String taskId) {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement();
             var rs = st.executeQuery(
                 "SELECT count(1) FROM task_id_void WHERE task_id = '" + taskId + "'")) {
            rs.next();
            return rs.getInt(1);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String voidReason(String taskId) {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement();
             var rs = st.executeQuery(
                 "SELECT reason FROM task_id_void WHERE task_id = '" + taskId + "'")) {
            rs.next();
            return rs.getString(1);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}