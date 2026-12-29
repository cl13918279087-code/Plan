package com.bank.cutplan.application.user;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.user.domain.repository.UserRepository;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 用户姓名用例（切片 S-39）。
 *
 * <p>两条入口：请求头透传的「顺手记一下」与界面批量取名。前者<b>永不抛错</b>——
 * 请求头脏了不能把用户正在做的事打断，顶多是这个人的姓名不落库（界面回落编号）。
 * 后者参数非法一律 E10001：静默忽略坏的编号会让维护页以为「查了但没这个人」。
 */
public class UserNameService {

    /** 一次最多取的编号数：再多就不是界面批量取名，应当走维护页分页。 */
    static final int MAX_IDS = 200;

    private final UserRepository repository;

    public UserNameService(UserRepository repository) {
        this.repository = repository;
    }

    /**
     * 按请求头 {@code X-User-Id} / {@code X-User-Name} 记一次姓名。
     *
     * @return true 表示本次确实写入了（同名已存在或人工改过名时返回 false）
     */
    public boolean captureFromHeaders(String userIdHeader, String userNameHeader) {
        if (userIdHeader == null || userNameHeader == null) {
            return false;
        }
        String idText = userIdHeader.trim();
        String name = userNameHeader.trim();
        // 两者齐全才写：只有编号没有姓名时写空值会让界面显示空白而不是回落 #编号
        if (idText.isEmpty() || name.isEmpty()) {
            return false;
        }
        long userId;
        try {
            userId = Long.parseLong(idText);
        } catch (NumberFormatException ex) {
            return false;
        }
        // 中文姓名在网关侧可能按 URL 编码透传，未解码的 %XX 串当姓名存下去比没有更糟
        if (name.indexOf('%') >= 0) {
            return false;
        }
        return repository.upsertFromGateway(userId, name);
    }

    /**
     * 批量取姓名（{@code ids} 为逗号分隔的编号）。
     *
     * @throws BusinessException E10001 任一编号非法、非正、重复超过上限或超过 {@link #MAX_IDS} 个
     */
    public Map<Long, String> names(String ids) {
        String text = ids == null ? "" : ids.trim();
        if (text.isEmpty()) {
            return repository.findNames(Set.of());
        }
        Set<Long> parsed = new LinkedHashSet<>();
        for (String token : text.split(",", -1)) {
            String t = token.trim();
            if (t.isEmpty()) {
                throw new BusinessException(ErrorCode.E10001, "ids 含空编号：" + ids);
            }
            long id;
            try {
                id = Long.parseLong(t);
            } catch (NumberFormatException ex) {
                throw new BusinessException(ErrorCode.E10001, "ids 含非法编号：" + t);
            }
            if (id <= 0) {
                throw new BusinessException(ErrorCode.E10001, "ids 含非正编号：" + t);
            }
            parsed.add(id);
        }
        if (parsed.size() > MAX_IDS) {
            throw new BusinessException(ErrorCode.E10001, "一次最多查询 " + MAX_IDS + " 个编号");
        }
        return repository.findNames(parsed);
    }
}
