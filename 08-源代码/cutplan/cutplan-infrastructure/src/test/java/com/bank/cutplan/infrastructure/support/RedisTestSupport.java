package com.bank.cutplan.infrastructure.support;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 集成测试的 Redis 来源：优先用 Testcontainers 拉起真实 Redis，拿不到容器时退回外部实例。
 *
 * <p><b>为什么必须真 Redis。</b>编辑锁与预览令牌要验的是内存实现验不出来的性质：
 * {@code SET NX} 真的互斥、Lua 脚本只放行持有者、{@code TTL} 到点真的消失、
 * {@code GETDEL} 真的只取一次。这些换成 {@code HashMap} 全部「通过」，但生产上会丢锁、会重放。
 *
 * <p><b>为什么不静默跳过。</b>过去的做法是「连不上就 {@code Assumptions} 跳过」，
 * 结果是 CI 上这两个类的 9 个用例长期报 Green 却一个都没跑——「没有测」看起来像「测过了」。
 * 现在改成：没有 Redis 容器又没指定外部实例时**明确失败**，逼环境把 Docker 准备好。
 */
public final class RedisTestSupport {

    private static final DockerImageName IMAGE = DockerImageName.parse("redis:7-alpine");

    private static GenericContainer<?> container;
    private static String host;
    private static int port;
    private static boolean resolved;

    private RedisTestSupport() {
    }

    public static synchronized String host() {
        resolve();
        return host;
    }

    public static synchronized int port() {
        resolve();
        return port;
    }

    public static synchronized boolean usingContainer() {
        resolve();
        return container != null;
    }

    private static void resolve() {
        if (resolved) {
            return;
        }
        resolved = true;

        String externalHost = System.getProperty("it.redis.host");
        if (externalHost != null && !externalHost.isBlank()) {
            host = externalHost;
            port = Integer.getInteger("it.redis.port", 6379);
            return;
        }

        try {
            GenericContainer<?> started = new GenericContainer<>(IMAGE).withExposedPorts(6379);
            started.start();
            container = started;
            host = started.getHost();
            port = started.getMappedPort(6379);
        } catch (RuntimeException e) {
            throw new IllegalStateException(
                "集成测试需要 Redis：无法启动 Testcontainers（Docker 不可用？）。"
                    + "请启动 Docker，或用 -Dit.redis.host/-Dit.redis.port 指定外部实例。"
                    + "原始错误：" + e.getMessage(), e);
        }
    }
}