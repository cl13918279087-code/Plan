package com.bank.cutplan.adapter.web.meta;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.application.meta.CustomFieldValueService;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 任务级自定义字段取值接口（需求 4.19.3，S-18c2）。
 *
 * <p>用 {@code PUT} 而不是 {@code PATCH}：请求体是「本次要写的列」，
 * 但语义上仍然允许只提交一部分列（未出现的键保持原值），显式 {@code null} 才清空——
 * 这层语义在 {@link CustomFieldValueService#save} 里，控制器不重复判断。
 *
 * <p>返回合并后的完整取值：前端拿到就能直接渲染整块面板，不必再发一次 GET。
 */
@RestController
@RequestMapping("/api/v1/plans/{planId}/tasks/{taskPk}/custom-values")
public class TaskCustomValueController {

    private final CustomFieldValueService service;

    public TaskCustomValueController(CustomFieldValueService service) {
        this.service = service;
    }

    /** 读某任务的全部自定义字段取值（空对象表示从未录入）。 */
    @GetMapping
    public ApiResponse<Map<String, Object>> list(@PathVariable long planId,
                                                 @PathVariable long taskPk) {
        return ApiResponse.ok(service.list(planId, taskPk), TraceIdFilter.current());
    }

    /** 录入/修正若干列取值；未知列 404 E30508，取值不合法 400 E30506。 */
    @PutMapping
    public ApiResponse<Map<String, Object>> save(
        @PathVariable long planId,
        @PathVariable long taskPk,
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @RequestBody(required = false) Map<String, Object> body) {
        if (body == null) {
            throw new BusinessException(ErrorCode.E30506, "请求体不能为空");
        }
        // 复制成可变表：Jackson 反序列化结果未必可变，服务层会读取但不再改它
        Map<String, Object> incoming = new LinkedHashMap<>(body);
        return ApiResponse.ok(service.save(planId, taskPk, incoming, parseUser(userId)),
            TraceIdFilter.current());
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
}