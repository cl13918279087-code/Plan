package com.bank.cutplan.application.user;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditAction;
import com.bank.cutplan.shared.audit.AuditEntry;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.user.domain.AppUser;
import com.bank.cutplan.user.domain.repository.UserRepository;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.transaction.annotation.Transactional;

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

    /** 维护页每页上限：超过就说明前端没用分页控件。 */
    static final int MAX_PAGE_SIZE = 200;

    /** 姓名长度上限，与库约束 {@code ck_app_user_name} 一致。 */
    static final int NAME_MAX = 64;

    private final UserRepository repository;
    private final AuditLogRepository auditLog;

    public UserNameService(UserRepository repository, AuditLogRepository auditLog) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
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
     * <p>S-87：{@code operatorId} 缺失为 0 报 E10002（与 S-83/S-84 同口径：只要已认证）。
     * 用户名录是全系统共享数据，不在计划级授权范围，但也不该给匿名调用方整表枚举。
     *
     * @param operatorId 调用人编号（只取请求头 {@code X-User-Id}）
     * @throws BusinessException E10002 未认证；E10001 任一编号非法、非正、重复超过上限或超过 {@link #MAX_IDS} 个
     */
    public Map<Long, String> names(String ids, long operatorId) {
        if (operatorId <= 0) {
            throw new BusinessException(ErrorCode.E10002);
        }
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

    /**
     * 维护页分页列表（按编号升序，含来源）。
     *
     * @param page 页码，从 1 起
     * @param size 每页条数，1..{@link #MAX_PAGE_SIZE}
     * @param operatorId 调用人编号（只取请求头 {@code X-User-Id}）
     * @throws BusinessException E10002 未认证（S-87）；E10001 页码/每页条数越界（不静默夹紧：前端传错应当看得见）
     */
    public UserPage list(int page, int size, long operatorId) {
        if (operatorId <= 0) {
            throw new BusinessException(ErrorCode.E10002);
        }
        if (page < 1) {
            throw new BusinessException(ErrorCode.E10001, "page 必须从 1 开始：" + page);
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new BusinessException(ErrorCode.E10001, "size 须在 1~" + MAX_PAGE_SIZE + "：" + size);
        }
        long total = repository.countAll();
        List<AppUser> items = repository.listPage((page - 1) * size, size);
        return new UserPage(items, total, page, size);
    }

    /**
     * 维护页改名（写 {@code source='MANUAL'} 并记审计）。
     *
     * <p>三条必须在这里定的口径：
     * <ol>
     *   <li><b>未登录不改名</b>：{@code operatorId} 缺失为 0，报 E10002——审计要求操作人，
     *       缺了就是一个「无人认领」的改名</li>
     *   <li><b>编号不存在报 E10001</b>：不默默插一条新姓名（那等于用改名接口造档案）</li>
     *   <li><b>同名不动</b>：已是 MANUAL 且姓名相同时不写库也不记审计，否则每次点保存
     *       都会多一条无意义的审计</li>
     * </ol>
     *
     * @param userId     被改名的编号
     * @param newName    新姓名（前后空白去掉；空/超 64 字 E10001）
     * @param operatorId 操作人（取请求头 {@code X-User-Id}）
     */
    @Transactional(rollbackFor = Exception.class)
    public AppUser rename(long userId, String newName, long operatorId) {
        if (operatorId <= 0) {
            throw new BusinessException(ErrorCode.E10002);
        }
        if (userId <= 0) {
            throw new BusinessException(ErrorCode.E10001, "用户编号非法：" + userId);
        }
        String name = newName == null ? "" : newName.trim();
        if (name.isEmpty() || name.length() > NAME_MAX) {
            throw new BusinessException(ErrorCode.E10001, "姓名须为 1~" + NAME_MAX + " 字");
        }
        AppUser current = repository.findById(userId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E10001, "用户不存在：" + userId));
        if (AppUser.SOURCE_MANUAL.equals(current.source()) && name.equals(current.userName())) {
            return current;
        }
        if (!repository.renameManual(userId, name)) {
            throw new BusinessException(ErrorCode.E10001, "用户不存在：" + userId);
        }
        auditLog.write(new AuditEntry(null, AuditAction.USER_CHANGE, "APP_USER", String.valueOf(userId),
            Map.of("userName", current.userName()), Map.of("userName", name),
            operatorId, AuditEntry.RESULT_SUCCESS));
        return AppUser.restore(userId, name, AppUser.SOURCE_MANUAL);
    }

    /** 维护页一页数据（总数给分页器，不靠前端猜）。 */
    public record UserPage(List<AppUser> items, long total, int page, int size) {
    }
}
