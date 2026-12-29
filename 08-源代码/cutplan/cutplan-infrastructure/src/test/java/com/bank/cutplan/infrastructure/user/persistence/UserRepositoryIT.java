package com.bank.cutplan.infrastructure.user.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import com.bank.cutplan.user.domain.repository.UserRepository;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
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
 * 用户姓名仓储集成测试（切片 S-39），跑真实 PostgreSQL。
 *
 * <p>只有真库才验得出的三件事：upsert 冲突分支、{@code source='MANUAL'} 不被网关覆写、
 * 批量 {@code IN} 查询与空集合守卫（空 IN 在 PG 上是语法错误而非空结果）。
 */
class UserRepositoryIT {

    private static final String URL = PostgresTestSupport.url();
    private static final String USER = PostgresTestSupport.username();
    private static final String PASSWORD = PostgresTestSupport.password();

    private static SqlSessionFactory factory;

    private SqlSession session;
    private UserRepository repo;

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
        cfg.addMapper(AppUserMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        exec("DELETE FROM app_user");
        session = factory.openSession(true);
        repo = new MyBatisUserRepository(session.getMapper(AppUserMapper.class));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    private static void exec(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    @Test
    @DisplayName("upsert：首次写入成功，同名再写返回 false，异名覆盖")
    void upsertInsertThenUpdate() {
        assertThat(repo.upsertFromGateway(11L, "张三")).isTrue();
        assertThat(repo.findNames(List.of(11L))).containsEntry(11L, "张三");
        // 同名再写：SQL 影响 0 行（WHERE 不成立），不当作写入成功
        assertThat(repo.upsertFromGateway(11L, "张三")).isFalse();
        assertThat(repo.upsertFromGateway(11L, "张三丰")).isTrue();
        assertThat(repo.findNames(List.of(11L))).containsEntry(11L, "张三丰");
    }

    @Test
    @DisplayName("人工改名（MANUAL）不被网关透传覆写")
    void manualNameIsNotOverwrittenByGateway() throws Exception {
        repo.upsertFromGateway(12L, "李四");
        exec("UPDATE app_user SET user_name = '李四(财务部)', source = 'MANUAL' WHERE user_id = 12");

        assertThat(repo.upsertFromGateway(12L, "李四")).isFalse();
        assertThat(repo.findNames(List.of(12L))).containsEntry(12L, "李四(财务部)");
    }

    @Test
    @DisplayName("批量取名：缺的编号不出现；空集合不触库；姓名空白/超长/非正编号不写")
    void batchFindAndGuards() {
        repo.upsertFromGateway(21L, "王五");
        repo.upsertFromGateway(22L, "赵六");

        Map<Long, String> names = repo.findNames(List.of(21L, 22L, 99L));
        assertThat(names).containsOnlyKeys(21L, 22L).containsEntry(21L, "王五").containsEntry(22L, "赵六");
        assertThat(repo.findNames(List.of())).isEmpty();

        assertThat(repo.upsertFromGateway(23L, "   ")).isFalse();
        assertThat(repo.upsertFromGateway(24L, "名".repeat(65))).isFalse();
        assertThat(repo.upsertFromGateway(0L, "无编号")).isFalse();
        assertThat(repo.findNames(List.of(23L, 24L, 0L))).isEmpty();
    }

    @Test
    @DisplayName("维护页：分页按编号升序、offset/limit 生效、total 为全量；limit 非正返回空不报错")
    void listPageAndCount() {
        repo.upsertFromGateway(32L, "乙");
        repo.upsertFromGateway(31L, "甲");
        repo.upsertFromGateway(33L, "丙");

        assertThat(repo.countAll()).isEqualTo(3);
        assertThat(repo.listPage(0, 2)).extracting(user -> user.userId()).containsExactly(31L, 32L);
        assertThat(repo.listPage(2, 2)).extracting(user -> user.userId()).containsExactly(33L);
        // 源默认 GATEWAY
        assertThat(repo.listPage(0, 1).get(0).source()).isEqualTo("GATEWAY");
        assertThat(repo.listPage(-5, 2)).hasSize(2);
        // 非正 limit：不能拼出 LIMIT -1（PG 报错）也不能静默给一页
        assertThat(repo.listPage(0, 0)).isEmpty();
        assertThat(repo.listPage(0, -3)).isEmpty();
    }

    @Test
    @DisplayName("人工改名：写 MANUAL 且之后网关透传改不回去；编号不存在返回 false 不插新行")
    void renameManualBeatsGateway() {
        repo.upsertFromGateway(51L, "旧名");
        assertThat(repo.findById(51L)).isPresent()
            .get().satisfies(u -> assertThat(u.source()).isEqualTo("GATEWAY"));

        assertThat(repo.renameManual(51L, "  新名  ")).isTrue();
        assertThat(repo.findById(51L)).isPresent().get().satisfies(u -> {
            assertThat(u.userName()).isEqualTo("新名");
            assertThat(u.source()).isEqualTo("MANUAL");
        });
        // 改名后网关再透传旧名：不得盖回去
        assertThat(repo.upsertFromGateway(51L, "旧名")).isFalse();
        assertThat(repo.findNames(List.of(51L))).containsEntry(51L, "新名");

        assertThat(repo.renameManual(99L, "无名氏")).isFalse();
        assertThat(repo.countAll()).isEqualTo(1);
        // 守卫：空名/超长/非正编号不写也不报错
        assertThat(repo.renameManual(51L, "   ")).isFalse();
        assertThat(repo.renameManual(51L, "名".repeat(65))).isFalse();
        assertThat(repo.renameManual(0L, "零号")).isFalse();
        assertThat(repo.findById(0L)).isEmpty();
        assertThat(repo.findById(51L).orElseThrow().userName()).isEqualTo("新名");
    }
}
