package com.bank.cutplan.user.domain.repository;

import com.bank.cutplan.user.domain.AppUser;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 用户姓名仓储端口（切片 S-39 / S-39a2）。
 *
 * <p>读有两条：按编号集合批量取姓名（检查器用）、按编号单查与分页（维护页用）。
 * 单查只服务于改名——改名要拿旧名写审计；批量取名仍是检查器的唯一读法，
 * 不允许调用方在循环里单查 N 次。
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

    /**
     * 按编号取一条姓名映射（维护页改名要拿旧名写审计）。
     *
     * @return 查不到返回空，调用方不得把「查不到」当成某个默认姓名
     */
    Optional<AppUser> findById(long userId);

    /**
     * 按编号升序分页列出姓名映射（维护页）。
     *
     * @param offset 偏移量，负数按 0 处理
     * @param limit  每页条数，必须为正（非正直接返回空表，不能拼出 {@code LIMIT -1}）
     */
    List<AppUser> listPage(int offset, int limit);

    /** 姓名映射总条数（分页用）。 */
    long countAll();

    /**
     * 人工改名：写姓名、把 {@code source} 置为 {@code MANUAL}、刷 {@code updated_at}。
     *
     * <p>改名落库后网关透传再收到同一个人的旧姓名也不会把它改回去（见 upsert 的 WHERE）。
     *
     * @return 是否命中一行（false = 该编号不存在）
     */
    boolean renameManual(long userId, String userName);
}
