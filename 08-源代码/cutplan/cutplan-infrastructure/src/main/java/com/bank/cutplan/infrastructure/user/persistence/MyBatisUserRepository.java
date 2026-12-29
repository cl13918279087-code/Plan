package com.bank.cutplan.infrastructure.user.persistence;

import com.bank.cutplan.user.domain.AppUser;
import com.bank.cutplan.user.domain.repository.UserRepository;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 用户姓名仓储的 MyBatis 实现（切片 S-39）。
 */
@Component
public class MyBatisUserRepository implements UserRepository {

    private static final int NAME_MAX = 64;

    private final AppUserMapper mapper;

    public MyBatisUserRepository(AppUserMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public boolean upsertFromGateway(long userId, String userName) {
        String name = userName == null ? "" : userName.trim();
        // 空姓名写进去，检查器会显示空白而不是回落 #编号；超长名截断等于把别人的名字改错
        if (name.isEmpty() || name.length() > NAME_MAX || userId <= 0) {
            return false;
        }
        return mapper.upsertGateway(userId, name) > 0;
    }

    @Override
    public Map<Long, String> findNames(Collection<Long> ids) {
        Map<Long, String> result = new HashMap<>();
        // 空集合在真库上是 IN () 语法错误，且本就无事可查
        if (ids == null || ids.isEmpty()) {
            return result;
        }
        for (AppUserMapper.AppUserRow row : mapper.findNames(ids)) {
            result.put(row.userId, row.userName);
        }
        return result;
    }

    @Override
    public Optional<AppUser> findById(long userId) {
        if (userId <= 0) {
            return Optional.empty();
        }
        AppUserMapper.AppUserRow row = mapper.findById(userId);
        // 行存在但姓名为 NULL 在库约束下不可能；真出现时当查不到，不让界面显示空白
        if (row == null || row.userName == null) {
            return Optional.empty();
        }
        return Optional.of(AppUser.restore(row.userId, row.userName, row.source));
    }

    @Override
    public List<AppUser> listPage(int offset, int limit) {
        // limit 非正在 PG 上是 LIMIT -1 报错 / LIMIT 0 静默空页，两者都不该由调用方承担
        if (limit <= 0) {
            return List.of();
        }
        int from = Math.max(offset, 0);
        List<AppUser> out = new ArrayList<>();
        for (AppUserMapper.AppUserRow row : mapper.listPage(from, limit)) {
            out.add(AppUser.restore(row.userId, row.userName, row.source));
        }
        return out;
    }

    @Override
    public long countAll() {
        return mapper.countAll();
    }

    @Override
    public boolean renameManual(long userId, String userName) {
        String name = userName == null ? "" : userName.trim();
        // 与网关 upsert 同一道守卫：空名/超长名在库里会被 CHECK 拒绝或静默改错名字
        if (name.isEmpty() || name.length() > NAME_MAX || userId <= 0) {
            return false;
        }
        return mapper.renameManual(userId, name) == 1;
    }
}
