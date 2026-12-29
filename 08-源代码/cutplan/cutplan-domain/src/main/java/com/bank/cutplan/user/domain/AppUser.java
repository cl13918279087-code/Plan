package com.bank.cutplan.user.domain;

/**
 * 用户姓名映射（切片 S-39，G-30d-1；陈黎 2026-12-29 定 A+C 方案）。
 *
 * <p>只承载「编号 → 姓名」一件事。姓名缺失时不造空壳对象：调用方拿到的是
 * 「查不到」而不是一个空串，界面才能回落成 {@code #编号} 而不是显示一片空白。
 */
public final class AppUser {

    public static final String SOURCE_GATEWAY = "GATEWAY";
    public static final String SOURCE_MANUAL = "MANUAL";

    private final long userId;
    private final String userName;
    private final String source;

    private AppUser(long userId, String userName, String source) {
        this.userId = userId;
        this.userName = userName;
        this.source = source;
    }

    /** 还原一条已存在的姓名映射。 */
    public static AppUser restore(long userId, String userName, String source) {
        return new AppUser(userId, userName, normalizeSource(source));
    }

    public long userId() {
        return userId;
    }

    public String userName() {
        return userName;
    }

    public String source() {
        return source;
    }

    private static String normalizeSource(String source) {
        return SOURCE_MANUAL.equals(source) ? SOURCE_MANUAL : SOURCE_GATEWAY;
    }
}
