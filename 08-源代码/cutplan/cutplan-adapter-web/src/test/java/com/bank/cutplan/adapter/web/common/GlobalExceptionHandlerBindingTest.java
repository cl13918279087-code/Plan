package com.bank.cutplan.adapter.web.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 异常 → 状态码的兜底矩阵：客户端传错，必须回 4xx 而不是「系统繁忙 500」。
 *
 * <p>这条线被兜错的代价是真实的：前端看到 5xx 会重试，参数错重试一百次也还是错，
 * 只会把错误率刷成红线、把真正的问题埋掉。
 */
@DisplayName("GlobalExceptionHandler · 绑定与兜底")
class GlobalExceptionHandlerBindingTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();
    private final MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/plans");

    private static String messageOf(ResponseEntity<ApiResponse<Object>> resp) {
        return String.valueOf(resp.getBody() == null ? "" : resp.getBody().message());
    }

    @Test
    @DisplayName("缺少必填参数：400 E10001，提示里点名是哪个参数")
    void missingParameterBecomes400() {
        ResponseEntity<ApiResponse<Object>> resp = handler.handleBadRequest(
            new MissingServletRequestParameterException("planId", "Long"));

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().code()).isEqualTo("E10001");
        assertThat(messageOf(resp)).contains("planId");
    }

    @Test
    @DisplayName("参数类型对不上：400，提示里带参数名与非法取值（方便前端定位）")
    void typeMismatchBecomes400() {
        ResponseEntity<ApiResponse<Object>> resp = handler.handleBadRequest(
            new MethodArgumentTypeMismatchException("abc", Long.class, "planId", null,
                new NumberFormatException("For input string: abc")));

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(messageOf(resp)).contains("planId").contains("abc");
    }

    @Test
    @DisplayName("约束校验失败：400，多条违规按「；」串起来")
    void constraintViolationBecomes400() {
        ConstraintViolation<?> v1 = mockViolation("size", "每页最多 100 条");
        ConstraintViolation<?> v2 = mockViolation("page", "页码不能小于 1");
        Set<ConstraintViolation<?>> violations = new LinkedHashSet<>(List.of(v1, v2));

        ResponseEntity<ApiResponse<Object>> resp =
            handler.handleBadRequest(new ConstraintViolationException(violations));

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(messageOf(resp)).contains("每页最多 100 条").contains("页码不能小于 1");
    }

    private static ConstraintViolation<?> mockViolation(String path, String message) {
        ConstraintViolation<?> v = mock(ConstraintViolation.class);
        Path p = mock(Path.class);
        when(p.toString()).thenReturn(path);
        when(v.getPropertyPath()).thenReturn(p);
        when(v.getMessage()).thenReturn(message);
        return v;
    }

    @Test
    @DisplayName("字段校验失败但一条错误都没有：退回通用文案，不能拼出空消息")
    void emptyBindingResultFallsBack() {
        ResponseEntity<ApiResponse<Object>> resp = handler.handleValidation(new BindException(
            new Object(), "createTaskRequest"));

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(messageOf(resp)).contains("请求参数不合法");
    }

    @Test
    @DisplayName("路径不存在：404 E10008，提示里带回原路径（不让人猜是不是服务挂了）")
    void noResourceBecomes404() {
        ResponseEntity<ApiResponse<Object>> resp = handler.handleNoResource(
            new NoResourceFoundException(HttpMethod.GET, "/api/v1/plans/99999/nope"), req);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().code()).isEqualTo("E10008");
        assertThat(messageOf(resp)).contains("/api/v1/plans");
    }

    @Test
    @DisplayName("未知异常：500 E10005，且不把堆栈细节泄露到响应里")
    void unknownBecomes500WithoutLeak() {
        ResponseEntity<ApiResponse<Object>> resp =
            handler.handleUnknown(new IllegalStateException("jdbc://secret-host:5432 连接失败"), req);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(resp.getBody().code()).isEqualTo("E10005");
        assertThat(messageOf(resp)).doesNotContain("secret-host").doesNotContain("jdbc");
    }

    @Test
    @DisplayName("HandlerMethodValidationException：把每条默认消息拼起来（Spring 6.1 的 @Min/@Max 走这里）")
    void handlerMethodValidationMessagesAreJoined() {
        var result = mock(org.springframework.web.method.annotation.HandlerMethodValidationException.class);
        var validationResult = mock(
            org.springframework.validation.method.ParameterValidationResult.class);
        var err1 = mock(org.springframework.context.MessageSourceResolvable.class);
        var err2 = mock(org.springframework.context.MessageSourceResolvable.class);
        when(err1.getDefaultMessage()).thenReturn("size 最大 100");
        when(err2.getDefaultMessage()).thenReturn("page 最小 1");
        when(validationResult.getResolvableErrors())
            .thenReturn(List.of(err1, err2));
        when(result.getAllValidationResults()).thenReturn(List.of(validationResult));

        ResponseEntity<ApiResponse<Object>> resp = handler.handleBadRequest(result);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(messageOf(resp)).contains("size 最大 100").contains("page 最小 1");
    }

    @Test
    @DisplayName("兜底：message 为空时不留 null（前端直接拼字符串）")
    void fallbackMessageNeverNull() {
        ResponseEntity<ApiResponse<Object>> resp = handler.handleUnknown(new RuntimeException(), req);

        assertThat(messageOf(resp)).isNotBlank().doesNotContain("null");
    }
}