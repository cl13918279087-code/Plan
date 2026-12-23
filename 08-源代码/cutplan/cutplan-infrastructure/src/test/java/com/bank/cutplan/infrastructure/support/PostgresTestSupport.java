package com.bank.cutplan.infrastructure.support;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 集成测试的数据库来源：优先用 Testcontainers 拉起真实 PostgreSQL，拿不到容器时退回外部库。
 *
 * <p><b>为什么是容器而不是本机库。</b>仓储层的价值全在「真库才验得出来」的那些点上：
 * {@code timestamptz} / {@code bigint[]} / 自增主键回填 / {@code version} 条件更新 /
 * 部分唯一索引 / {@code ON CONFLICT}。用 H2 或内存库替代，测的是另一套 SQL 方言，
 * 等于把这几类缺陷留在生产。而依赖「本机装好一个库」的问题是：装不装库、库是哪个版本，
 * 决定了仓储层有没有被测过——CI 与开发机结果不一致，测试就失去意义。
 *
 * <p><b>为什么保留外部库退路。</b>没有 Docker 的环境（部分构建机、离线演示机）不该
 * 因此完全跑不了集成测试。此时若显式给了 {@code -Dit.db.url}，就直接用它；
 * 两者都没有则明确失败并说清原因，而不是悄悄跳过——跳过会让「没有测」看起来像「测过了」。
 *
 * <p><b>容器只起一次。</b>failsafe 默认单进程串行跑全部 {@code *IT}，18 个测试类共用
 * 一个容器；每个类自己 {@code TRUNCATE} 清理数据，互不干扰。容器随 JVM 退出被回收。
 */
public final class PostgresTestSupport {

    /** 与本地开发库同大版本，避免「本地能过、容器不过」的方言差异。 */
    private static final DockerImageName IMAGE = DockerImageName.parse("postgres:16-alpine");

    private static final String DB_NAME = "cutplan_test";
    private static final String DB_USER = "cutplan";
    private static final String DB_PASSWORD = "cutplan_test";

    private static PostgreSQLContainer<?> container;
    private static String url;
    private static String user;
    private static String password;
    private static boolean resolved;

    private PostgresTestSupport() {
    }

    /**
     * 数据库连接地址。
     *
     * <p>首次调用时决定来源（容器或外部库），之后恒定返回同一个地址——
     * 各测试类的 {@code static final URL} 在类初始化时取它，必须稳定。
     */
    public static synchronized String url() {
        resolve();
        return url;
    }

    public static synchronized String username() {
        resolve();
        return user;
    }

    public static synchronized String password() {
        resolve();
        return password;
    }

    /** 容器是否真的起来了（供测试打印来源，便于排查「到底连的哪个库」）。 */
    public static synchronized boolean usingContainer() {
        resolve();
        return container != null;
    }

    private static void resolve() {
        if (resolved) {
            return;
        }
        resolved = true;

        String externalUrl = System.getProperty("it.db.url");
        if (externalUrl != null && !externalUrl.isBlank()) {
            url = externalUrl;
            user = System.getProperty("it.db.user", DB_USER);
            password = System.getProperty("it.db.password", DB_PASSWORD);
            return;
        }

        try {
            PostgreSQLContainer<?> started = new PostgreSQLContainer<>(IMAGE)
                .withDatabaseName(DB_NAME)
                .withUsername(DB_USER)
                .withPassword(DB_PASSWORD)
                // 容器内 PG 默认只监听本地；这里不起 SSL，测试无此需要
                .withEnv("POSTGRES_INITDB_ARGS", "--encoding=UTF8 --locale=C");
            started.start();
            container = started;
            url = started.getJdbcUrl();
            user = started.getUsername();
            password = started.getPassword();
        } catch (RuntimeException e) {
            throw new IllegalStateException(
                "集成测试需要 PostgreSQL：无法启动 Testcontainers（Docker 不可用？）。"
                    + "请启动 Docker，或用 -Dit.db.url/-Dit.db.user/-Dit.db.password 指定外部库。"
                    + "原始错误：" + e.getMessage(), e);
        }
    }

    /**
     * 建表：把 {@code classpath:db/migration} 的迁移跑一遍。
     *
     * <p>放在这里而不是各测试类里，是为了保证「同一个库只迁移一次」，
     * 也避免某个新加的测试类忘了迁移、用未建表的库跑出一堆假失败。
     */
    public static void migrate() {
        Flyway.configure()
            .dataSource(url(), username(), password())
            .locations("classpath:db/migration")
            .baselineOnMigrate(true)
            .load()
            .migrate();
    }

    /**
     * 清空全部业务表。
     *
     * <p>{@code TRUNCATE ... RESTART IDENTITY CASCADE} 一次清完并重置自增：
     * 测试里大量断言依赖「第一个插入的 id 是 1」，残留序列会让这类断言随机失败。
     */
    public static void truncateAll(String... tables) {
        if (tables.length == 0) {
            return;
        }
        try (Connection c = DriverManager.getConnection(url(), username(), password());
             Statement st = c.createStatement()) {
            for (String table : tables) {
                st.execute("TRUNCATE TABLE " + table + " RESTART IDENTITY CASCADE");
            }
        } catch (SQLException e) {
            throw new IllegalStateException("清表失败：" + String.join(",", tables), e);
        }
    }
}