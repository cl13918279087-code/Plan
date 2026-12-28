package com.bank.cutplan.adapter.web.common;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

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

    /**
     * 失败审计记录器。
     *
     * <p>可选注入（setter + required=false）：控制器契约测试里直接 {@code new} 本类，
     * 那里没有审计库，注入不上就跳过失败审计，不影响错误响应本身。
     */
    private FailureAuditRecorder failureAudit;

    /**
     * 上传大小上限（MB），只用于错误提示。
     *
     * <p>与 {@code spring.servlet.multipart.max-file-size} 保持一致；
     * 不在这里做实际拦截（拦截由容器完成），只负责把异常渲染成人话。
     */
    private long maxFileSizeMb = 32;

    @Value("${cutplan.upload.max-file-size-mb:32}")
    void setMaxFileSizeMb(long value) {
        this.maxFileSizeMb = value;
    }

    @Autowired(required = false)
    void setFailureAudit(FailureAuditRecorder recorder) {
        this.failureAudit = recorder;
    }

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
        auditFailure(req, code, message);
        // data 带上冲突上下文（如服务端当前值、编辑锁持有人）：
        // 前端要靠它渲染三列对比弹窗，只回一句「请刷新后重试」等于把活推给前端再查一次
        return ResponseEntity.status(code.httpStatus())
            .body(ApiResponse.fail(code.name(), message, ex.data(), traceId));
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

    /**
     * 请求体不是合法 JSON / 字段类型对不上（S-30c2 发现）。
     *
     * <p>Spring 在进入控制器之前就抛 {@code HttpMessageNotReadableException}，早先落到
     * {@code Exception} 兜底里回 500「系统繁忙」：客户端少一个引号就被报成服务端故障，
     * 前端会按 5xx 重试、监控错误率也被拉高。这是调用方的错，回 400 + {@code E10001}。
     *
     * <p>消息里只给「第几行第几列」，不回原始报文片段：请求体可能含业务数据，
     * 而错误响应会进日志与前端提示。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Object>> handleUnreadableBody(
            HttpMessageNotReadableException ex) {
        String traceId = TraceIdFilter.current();
        ErrorCode code = ErrorCode.E10001;
        String detail = ex.getMostSpecificCause().getMessage() == null ? "请求体不是合法 JSON"
            : "请求体不是合法 JSON（" + firstLine(ex.getMostSpecificCause().getMessage()) + "）";
        String message = code.message().replace("{0}", detail);
        log.warn("请求体解析失败 traceId={} detail={}", traceId, detail);
        return ResponseEntity.status(code.httpStatus())
            .body(ApiResponse.fail(code.name(), message, null, traceId));
    }

    /** Jackson 的解析消息多行带 " at [Source: ...]"，只取首行，避免把报文内容写进响应。 */
    private static String firstLine(String raw) {
        int cut = raw.indexOf('\n');
        String line = cut < 0 ? raw : raw.substring(0, cut);
        return line.length() > 120 ? line.substring(0, 120) + "…" : line;
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Object>> handleMethodNotAllowed(
            HttpRequestMethodNotSupportedException ex, HttpServletRequest req) {
        // 用错方法的客户端 bug 原来被兜成 500“系统繁忙”：它拉高了错误率、污染了监控的
        // RED 指标，值班还得去翻堆栈才能发现“只是发错了 GET”。405 自带 Allow 头，
        // 调用方一眼能看出该用哪个方法。
        String traceId = TraceIdFilter.current();
        ErrorCode code = ErrorCode.E10007;
        String message = code.message().replace("{0}", ex.getMethod());
        log.warn("方法不支持 traceId={} path={} method={} supported={}", traceId,
            req.getRequestURI(), ex.getMethod(), ex.getSupportedHttpMethods());
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(code.httpStatus());
        // 只取一次：getSupportedHttpMethods() 声明上可为 null，调用两次时 SpotBugs
        // 无法保证第二次非空（NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE）。
        Set<HttpMethod> supported = ex.getSupportedHttpMethods();
        if (supported != null) {
            builder.allow(supported.toArray(new HttpMethod[0]));
        }
        return builder.body(ApiResponse.fail(code.name(), message, null, traceId));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Object>> handleNoResource(NoResourceFoundException ex,
                                                               HttpServletRequest req) {
        // 路径写错/接口已下线：同样是 500→404。不能回 500，否则调用方会以为是服务端故障而重试
        String traceId = TraceIdFilter.current();
        ErrorCode code = ErrorCode.E10008;
        String message = code.message().replace("{0}", req.getRequestURI());
        log.warn("接口不存在 traceId={} path={}", traceId, req.getRequestURI());
        return ResponseEntity.status(code.httpStatus())
            .body(ApiResponse.fail(code.name(), message, null, traceId));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Object>> handleTooLarge(MaxUploadSizeExceededException ex,
                                                              HttpServletRequest req) {
        // 超限是用户侧可自解的问题，必须回 413 + 明确上限，不能熬成 500「系统繁忙」：
        // 用户看到「系统繁忙」只会重试同一个大文件，永远传不上去
        String traceId = TraceIdFilter.current();
        ErrorCode code = ErrorCode.E30606;
        String message = code.message().replace("{0}", String.valueOf(maxFileSizeMb));
        log.warn("上传超限 traceId={} path={} limit={}MB", traceId, req.getRequestURI(), maxFileSizeMb);
        return ResponseEntity.status(code.httpStatus())
            .body(ApiResponse.fail(code.name(), message, null, traceId));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Object>> handleUnknown(Exception ex, HttpServletRequest req) {
        String traceId = TraceIdFilter.current();
        ErrorCode code = ErrorCode.E10005;
        log.error("未捕获异常 traceId={} path={}", traceId, req.getRequestURI(), ex);
        auditFailure(req, code, code.message());
        return ResponseEntity.status(code.httpStatus())
            .body(ApiResponse.fail(code.name(), code.message(), null, traceId));
    }

    /**
     * 补一条失败审计（T-S4-07）。
     *
     * <p>只对「有明确操作人」的请求记：审计表的 operator_id 必填，
     * 匿名请求硬写会抛异常，把用户的原始错误盖成 500。
     */
    private void auditFailure(HttpServletRequest req, ErrorCode code, String message) {
        if (failureAudit == null) {
            return;
        }
        failureAudit.record(req, req.getHeader(FailureAuditRecorder.userHeader()), code, message);
    }

    /**
     * 参数绑定与校验失败：一律 400，不许掉到 500。
     *
     * <p>这几个异常如果不接住，就会被 {@code handleUnknown} 兜成 500：
     * <ul>
     *   <li>{@code MissingServletRequestParameterException}：必填的 {@code @RequestParam} 没传；</li>
     *   <li>{@code MethodArgumentTypeMismatchException}：参数类型对不上（比如时间串写错）；</li>
     *   <li>{@code HandlerMethodValidationException}：Spring 6.1 起控制器方法参数的
     *       {@code @Min/@Max/@NotNull} 校验失败走这个异常；</li>
     *   <li>{@code ConstraintViolationException}：类上有 {@code @Validated} 时的同一类校验。</li>
     * </ul>
     *
     * <p>为什么这条要较真：客户端传错参数是**调用方的问题**，回 5xx 会让前端
     * 误判成「服务端坏了」而重试，越重试越打；回 400 + E10001 才能让前端
     * 明确知道是「参数不合法」。
     */
    @ExceptionHandler({
        MissingServletRequestParameterException.class,
        MethodArgumentTypeMismatchException.class,
        HandlerMethodValidationException.class,
        ConstraintViolationException.class
    })
    public ResponseEntity<ApiResponse<Object>> handleBadRequest(Exception ex) {
        String traceId = TraceIdFilter.current();
        ErrorCode code = ErrorCode.E10001;
        String detail = describeBindingFailure(ex);
        String message = code.message().replace("{0}", detail);
        log.warn("参数校验失败 traceId={} detail={}", traceId, detail);
        return ResponseEntity.status(code.httpStatus())
            .body(ApiResponse.fail(code.name(), message, null, traceId));
    }

    private static String describeBindingFailure(Exception ex) {
        if (ex instanceof MissingServletRequestParameterException m) {
            return "缺少必填参数 " + m.getParameterName();
        }
        if (ex instanceof MethodArgumentTypeMismatchException m) {
            return "参数 " + m.getName() + " 取值不合法：" + m.getValue();
        }
        if (ex instanceof HandlerMethodValidationException m) {
            StringBuilder sb = new StringBuilder();
            m.getAllValidationResults().forEach(result -> result.getResolvableErrors().forEach(error -> {
                if (sb.length() > 0) {
                    sb.append('；');
                }
                sb.append(error.getDefaultMessage());
            }));
            return sb.length() == 0 ? "请求参数不合法" : sb.toString();
        }
        if (ex instanceof ConstraintViolationException m) {
            return m.getConstraintViolations().stream()
                .map(v -> v.getPropertyPath() + " " + v.getMessage())
                .reduce((a, b) -> a + "；" + b)
                .orElse("请求参数不合法");
        }
        return "请求参数不合法";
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
