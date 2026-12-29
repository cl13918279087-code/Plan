package com.bank.cutplan.infrastructure.user.persistence;

import com.bank.cutplan.user.domain.repository.UserRepository;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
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
}
