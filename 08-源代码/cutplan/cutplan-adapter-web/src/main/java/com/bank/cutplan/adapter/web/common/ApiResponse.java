package com.bank.cutplan.adapter.web.common;

/**
 * 统一响应体。字段固定：code / message / data / traceId。
 *
 * <p>约定（06-详细设计 §9.1）：
 * <ul>
 *   <li>成功时 code = "0"</li>
 *   <li>失败时 code = ErrorCode 名（如 E30204）</li>
 *   <li>前端只认 code 前缀分流，不解析 message 文本</li>
 * </ul>
 */
public record ApiResponse<T>(String code, String message, T data, String traceId) {

    public static final String OK = "0";

    public static <T> ApiResponse<T> ok(T data, String traceId) {
        return new ApiResponse<>(OK, "ok", data, traceId);
    }

    public static <T> ApiResponse<T> ok(String traceId) {
        return new ApiResponse<>(OK, "ok", null, traceId);
    }

    public static <T> ApiResponse<T> fail(String code, String message, T data, String traceId) {
        return new ApiResponse<>(code, message, data, traceId);
    }

    public boolean success() {
        return OK.equals(code);
    }
}
