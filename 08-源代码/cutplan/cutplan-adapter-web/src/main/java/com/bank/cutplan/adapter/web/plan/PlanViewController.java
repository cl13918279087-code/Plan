package com.bank.cutplan.adapter.web.plan;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.application.plan.PlanViewService;
import com.bank.cutplan.application.plan.PlanViewView;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 我的视图接口（需求 4.17.4，S-30c2；Q30-1 方案 A：每人一份、仅本人可见）。
 *
 * <p>三个动作：列本人视图（GET）、保存/同名覆盖（POST，upsert）、删本人视图（DELETE）。
 * 没有 PUT：保存就是 upsert，多一个 PUT 只会让前端两套调用路径、两套错误处理。
 *
 * <p><b>{@code criteria} 在这层转成 JSON 对象</b>：库里是 jsonb、领域里是文本，
 * 但接口若收发字符串，前端每次都要 {@code JSON.stringify} / {@code JSON.parse}，
 * 迟早有一处忘了导致条件变成 {@code "{\"keyword\":\"a\"}"} 这种带引号的字符串。
 * 入参 {@code criteria} 传对象即原样存；传字符串（如 {@code "abc"}）不在这里硬转，
 * 原样交给领域按「必须是 JSON 对象」（{@code E10001}）拒掉。
 *
 * <p>{@code ownerId} 只从 {@code X-User-Id} 头取（缺失或非数字退 0，由服务判
 * {@code E10002}）；请求体里即使带了 {@code ownerId} 也不读。
 */
@RestController
@RequestMapping("/api/v1/plans/{planId}/views")
public class PlanViewController {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final PlanViewService service;

    public PlanViewController(PlanViewService service) {
        this.service = service;
    }

    /** 本人存过的视图（按名称排序）。 */
    @GetMapping
    public ApiResponse<List<ViewResponse>> list(
        @PathVariable long planId,
        @RequestHeader(value = "X-User-Id", required = false) String userId) {
        List<ViewResponse> views = service.list(planId, parseUser(userId)).stream()
            .map(ViewResponse::of)
            .toList();
        return ApiResponse.ok(views, TraceIdFilter.current());
    }

    /** 保存（同名覆盖，主键不变）。 */
    @PostMapping
    public ApiResponse<ViewResponse> save(
        @PathVariable long planId,
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @RequestBody SaveRequest request) {
        String criteria = request.criteria() == null ? null : request.criteria().toString();
        PlanViewView saved = service.save(planId, parseUser(userId), request.name(), criteria);
        return ApiResponse.ok(ViewResponse.of(saved), TraceIdFilter.current());
    }

    /** 删除本人视图（不存在/已删/属于别人一律 403 E10003）。 */
    @DeleteMapping("/{viewId}")
    public ApiResponse<Void> delete(
        @PathVariable long planId,
        @PathVariable long viewId,
        @RequestHeader(value = "X-User-Id", required = false) String userId) {
        service.delete(planId, viewId, parseUser(userId));
        return ApiResponse.ok(TraceIdFilter.current());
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

    /** 保存请求体：{@code name} + 条件快照（JSON 对象）。 */
    public record SaveRequest(String name, JsonNode criteria) {
    }

    /** 响应：{@code criteria} 是 JSON 对象而非字符串（见类注释）。 */
    public record ViewResponse(long id, String name, JsonNode criteria) {

        static ViewResponse of(PlanViewView view) {
            return new ViewResponse(view.id(), view.name(), parse(view.criteria()));
        }

        /**
         * 把库里存的 JSON 文本读成对象树。
         *
         * <p>{@code criteria} 列是 jsonb，非法 JSON 根本落不进去，所以这个 catch
         * 正常路径走不到（不可达分支已登记，见切片文档 §四）；真走到只能是库被外部改坏，
         * 此时抛 IllegalStateException 而不是返回 null —— 静默把条件变空会让用户
         * 以为视图被清空了。
         */
        private static JsonNode parse(String json) {
            try {
                return MAPPER.readTree(json);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("视图条件不是合法 JSON：" + json, e);
            }
        }
    }
}
