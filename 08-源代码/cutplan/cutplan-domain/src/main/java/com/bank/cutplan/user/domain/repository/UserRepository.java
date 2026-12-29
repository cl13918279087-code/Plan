package com.bank.cutplan.user.domain.repository;

import java.util.Collection;
import java.util.Map;

/**
 * 用户姓名仓储端口（切片 S-39）。
 *
 * <p>只暴露两类动作：按请求头 upsert 一条、按编号集合批量取姓名。
 * 刻意不提供「按 id 单查」——批量取名是本场景唯一的读法，单查会让调用方在循环里查 N 次。
 */
public interface UserRepository {

    /**
     * 写入或更新一条姓名（同名不动，异名覆盖），返回是否真的写了。
     *
     * <p>姓名空白或超过 64 字一律<b>不写</b>并返回 false：存空串会让界面显示空白，
     * 存截断名则是静默改错名字（用户看到的是别人的半截名字）。
     */
    boolean upsertFromGateway(long userId, String userName);

    /**
     * 批量取姓名：返回「编号 → 姓名」，查不到的编号不出现在结果里。
     *
     * @param ids 编号集合；为空时不得触库（空 {@code IN ()} 在真库上是语法错误）
     */
    Map<Long, String> findNames(Collection<Long> ids);
}
