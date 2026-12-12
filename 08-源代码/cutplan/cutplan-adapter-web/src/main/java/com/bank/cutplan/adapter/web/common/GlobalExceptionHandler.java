package com.bank.cutplan.adapter.web.common;

import com.bank.cutplan.domain.shared.BusinessException;
import com.bank.cutplan.domain.shared.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全局异常处理器。
 *
 * <p>异常链（06-详细设计 §10.3）：
 * domain 抛 BusinessException → application 不捕获 → 此处按 ErrorCode.httpStatus 设响应码
 * → 组装 { code, message, data, traceId } → 5xx 打 ERROR 含堆栈，4xx 只打 WARN 不含堆栈。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Object>> handleBusiness(BusinessException ex,
                                                              HttpServletRequest req) {
        ErrorCode code = ex.code();
        String traceId = TraceIdFilter.current();
        String message = ex.renderMessage();
        if (code.httpStatus() >= 500) {
            log.error("业务异常 traceId={} path={} code={}", traceId, req.getRequestURI(), code, ex);
        } else {
            log.warn("业务异常 traceId={} path={} code={} msg={}", traceId, req.getRequestURI(), code, message);
        }
        return ResponseEntity.status(code.httpStatus())
            .body(ApiResponse.fail(code.name(), message, null, traceId));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, BindException.class})
    public ResponseEntity<ApiResponse<Object>> handleValidation(Exception ex) {
        String traceId = TraceIdFilter.current();
        String detail = extractFieldErrors(ex);
        ErrorCode code = ErrorCode.E10001;
        String message = code.message().replace("{0}", detail);
        log.warn("参数校验失败 traceId={} detail={}", traceId, detail);
        return ResponseEntity.status(code.httpStatus())
            .body(ApiResponse.fail(code.name(), message, null, traceId));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Object>> handleUnknown(Exception ex, HttpServletRequest req) {
        String traceId = TraceIdFilter.current();
        ErrorCode code = ErrorCode.E10005;
        log.error("未捕获异常 traceId={} path={}", traceId, req.getRequestURI(), ex);
        return ResponseEntity.status(code.httpStatus())
            .body(ApiResponse.fail(code.name(), code.message(), null, traceId));
    }

    private static String extractFieldErrors(Exception ex) {
        Map<String, String> errors = new HashMap<>();
        if (ex instanceof MethodArgumentNotValidException m) {
            for (FieldError fe : m.getBindingResult().getFieldErrors()) {
                errors.putIfAbsent(fe.getField(), fe.getDefaultMessage());
            }
        } else if (ex instanceof BindException b) {
            for (FieldError fe : b.getBindingResult().getFieldErrors()) {
                errors.putIfAbsent(fe.getField(), fe.getDefaultMessage());
            }
        }
        if (errors.isEmpty()) {
            return "请求参数不合法";
        }
        return errors.entrySet().stream()
            .map(e -> e.getKey() + " " + e.getValue())
            .reduce((a, b) -> a + "；" + b)
            .orElse("请求参数不合法");
    }
}
