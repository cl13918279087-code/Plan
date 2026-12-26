package com.bank.cutplan.adapter.web.meta;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.application.meta.CustomFieldCommand;
import com.bank.cutplan.application.meta.CustomFieldService;
import com.bank.cutplan.application.meta.CustomFieldView;
import com.bank.cutplan.meta.domain.model.CustomFieldType;
import com.bank.cutplan.meta.domain.model.CustomFieldValidation;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.math.BigDecimal;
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
 * 自定义字段定义接口（需求 4.19.2/4.19.4，S-18c）。
 *
 * <p>只有「列清单 / 新建 / 软删」三个动作，没有 PUT：字段定义改了名字或类型，
 * 存量任务值会悄悄变成脏数据，要改就是删旧建新（删除会走公式引用检查 {@code E30507}）。
 *
 * <p>删除返回 204 空体而非被删对象：软删后该行对外不可见，回显一份「已经不存在的数据」
 * 只会让调用方以为还能继续引用它。
 */
@RestController
@RequestMapping("/api/v1/plans/{planId}/custom-fields")
public class CustomFieldController {

    private final CustomFieldService service;

    public CustomFieldController(CustomFieldService service) {
        this.service = service;
    }

    /** 查询某计划的全部手工字段定义（按展示顺序）。 */
    @GetMapping
    public ApiResponse<List<CustomFieldView>> list(@PathVariable long planId) {
        return ApiResponse.ok(service.list(planId), TraceIdFilter.current());
    }

    /** 新建一个计划级手工字段。 */
    @PostMapping
    public ApiResponse<CustomFieldView> create(
        @PathVariable long planId,
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @RequestBody CreateRequest request) {
        CustomFieldView created = service.create(planId, request.toCommand(), parseUser(userId));
        return ApiResponse.ok(created, TraceIdFilter.current());
    }

    /** 软删一个字段定义（被公式列引用时 409 E30507）。 */
    @DeleteMapping("/{fieldId}")
    public ApiResponse<Void> delete(
        @PathVariable long planId,
        @PathVariable long fieldId,
        @RequestHeader(value = "X-User-Id", required = false) String userId) {
        service.delete(planId, fieldId, parseUser(userId));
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

    /** 新建请求体；{@code validation} 省略即无约束。 */
    public record CreateRequest(String fieldKey, String fieldName, String fieldType,
                                ValidationRequest validation) {

        CustomFieldCommand toCommand() {
            return new CustomFieldCommand(fieldKey, fieldName, parseType(fieldType),
                validation == null ? CustomFieldValidation.NONE : validation.toValidation());
        }

        /** 未知类型给出 {@code E30505} 而不是 500：客户端传错类型是配置错，不是服务端故障。 */
        private static CustomFieldType parseType(String raw) {
            if (raw == null || raw.isBlank()) {
                throw new BusinessException(ErrorCode.E30505, "fieldType 不能为空");
            }
            try {
                return CustomFieldType.valueOf(raw.trim());
            } catch (IllegalArgumentException e) {
                throw new BusinessException(ErrorCode.E30505, "未知字段类型：" + raw);
            }
        }
    }

    /** 校验配置请求体，对应 JSON Schema 子集五项。 */
    public record ValidationRequest(Boolean required, Integer minLength, Integer maxLength,
                                    String pattern, BigDecimal minimum, BigDecimal maximum,
                                    List<String> options) {

        CustomFieldValidation toValidation() {
            return new CustomFieldValidation(Boolean.TRUE.equals(required), minLength, maxLength,
                pattern, minimum, maximum, options);
        }
    }
}
