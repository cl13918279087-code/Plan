package com.bank.cutplan.adapter.web.user;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.application.user.UserNameService;
import com.bank.cutplan.user.domain.AppUser;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户姓名接口（需求 4.15.1，切片 S-39a2）。
 *
 * <p>三个动作：批量取名（检查器/列表显示操作人用）、维护页分页列表、改名。
 * 没有新建/删除：姓名只由「请求头透传自动落库」与「维护页改名」两条路进来，
 * 多一个新建接口就等于允许凭空造一个从未出现过的人。
 *
 * <p>改名是 PUT 而不是 PATCH：维护页只是把姓名整串换掉，没有部分更新语义。
 * {@code operatorId} 只从 {@code X-User-Id} 头取（缺失退 0，由服务判 E10002），
 * 请求体里即使带了也不读。
 */
@RestController
@RequestMapping("/api/v1/users")
public class UserController {

    private final UserNameService service;

    public UserController(UserNameService service) {
        this.service = service;
    }

    /** 批量取名：只返回查到的编号，查不到的缺省（界面回落 {@code #编号}）。 */
    @GetMapping("/names")
    public ApiResponse<Map<Long, String>> names(
        @RequestParam(value = "ids", required = false) String ids,
        @RequestHeader(value = "X-User-Id", required = false) String userId) {
        return ApiResponse.ok(service.names(ids, parseUser(userId)), TraceIdFilter.current());
    }

    /** 维护页分页列表（按编号升序）。 */
    @GetMapping
    public ApiResponse<UserPageResponse> list(
        @RequestParam(value = "page", defaultValue = "1") int page,
        @RequestParam(value = "size", defaultValue = "50") int size,
        @RequestHeader(value = "X-User-Id", required = false) String userId) {
        UserNameService.UserPage result = service.list(page, size, parseUser(userId));
        List<UserItem> items = result.items().stream().map(UserItem::of).toList();
        return ApiResponse.ok(
            new UserPageResponse(items, result.total(), result.page(), result.size()),
            TraceIdFilter.current());
    }

    /** 改名（写入 {@code source='MANUAL'}，不被后续请求头覆写）。 */
    @PutMapping("/{userId}")
    public ApiResponse<UserItem> rename(
        @PathVariable long userId,
        @RequestHeader(value = "X-User-Id", required = false) String operator,
        @RequestBody RenameRequest request) {
        AppUser renamed = service.rename(userId, request.name(), parseUser(operator));
        return ApiResponse.ok(UserItem.of(renamed), TraceIdFilter.current());
    }

    private static long parseUser(String userId) {
        if (userId == null || userId.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(userId.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** 改名请求体：只有姓名一个字段。 */
    public record RenameRequest(String name) {
    }

    /** 一条姓名映射（含来源，维护页要能看出是网关透传还是人工改的）。 */
    public record UserItem(long userId, String userName, String source) {

        static UserItem of(AppUser user) {
            return new UserItem(user.userId(), user.userName(), user.source());
        }
    }

    /** 分页响应：总数给分页器，不靠前端猜。 */
    public record UserPageResponse(List<UserItem> items, long total, int page, int size) {
    }
}
