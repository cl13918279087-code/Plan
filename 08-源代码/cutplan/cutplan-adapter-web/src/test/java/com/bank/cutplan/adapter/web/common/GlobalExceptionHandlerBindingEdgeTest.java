package com.bank.cutplan.adapter.web.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.BindException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

/**
 * 参数校验失败的分支边界（切片 45）。
 *
 * <p>这几个分支的共同点是「很少走到，但一走到就决定前端看到 400 还是 500」：
 * 表单绑定失败（{@code BindException}）、校验异常里一条消息都没有、
 * 以及将来新加异常类型忘了登记到 {@code @ExceptionHandler} 的兜底分支。
 * 前端拿到 5xx 会当服务端故障重试，拿到 400 才会去改入参，所以这里逐条锁住。
 */
@DisplayName("GlobalExceptionHandler · 校验分支边界")
class GlobalExceptionHandlerBindingEdgeTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    @DisplayName("表单绑定失败（非 @RequestBody）：400，提示带字段名与原因")
    void plainBindExceptionBecomes400WithFieldDetail() {
        BeanPropertyBindingResult result = new BeanPropertyBindingResult(new TaskForm(), "form");
        result.rejectValue("taskId", "NotBlank", "任务编号不能为空");

        ResponseEntity<ApiResponse<Object>> resp = handler.handleValidation(new BindException(result));

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().code()).isEqualTo("E10001");
        assertThat(resp.getBody().message()).contains("taskId").contains("任务编号不能为空");
    }

    @Test
    @DisplayName("同一字段多条错误只留第一条：提示不能因为重复绑定而变成长串")
    void sameFieldKeepsFirstMessageOnly() {
        BeanPropertyBindingResult result = new BeanPropertyBindingResult(new TaskForm(), "form");
        result.rejectValue("taskId", "NotBlank", "任务编号不能为空");
        result.rejectValue("taskId", "Size", "长度不能超过 32");

        ResponseEntity<ApiResponse<Object>> resp = handler.handleValidation(new BindException(result));
        String message = resp.getBody().message();

        assertThat(message).contains("任务编号不能为空").doesNotContain("长度不能超过 32");
    }

    /** 绑定目标必须有可读字段：`new Object()` 会让 rejectValue 直接抛 NotReadablePropertyException。 */
    public static class TaskForm {

        private String taskId;

        public String getTaskId() {
            return taskId;
        }

        public void setTaskId(String taskId) {
            this.taskId = taskId;
        }
    }

    @Test
    @DisplayName("方法参数校验异常但没有任何消息：退回通用文案，不拼出空提示")
    void validationExceptionWithoutMessagesFallsBack() {
        HandlerMethodValidationException ex = mock(HandlerMethodValidationException.class);
        when(ex.getAllValidationResults()).thenReturn(List.of());

        ResponseEntity<ApiResponse<Object>> resp = handler.handleBadRequest(ex);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().message()).contains("请求参数不合法");
    }

    @Test
    @DisplayName("兜底分支：未登记的校验异常类型也不能漏成 500")
    void unknownBadRequestTypeStillBecomes400() {
        ResponseEntity<ApiResponse<Object>> resp =
            handler.handleBadRequest(new IllegalStateException("不该走到这里的类型"));

        assertThat(resp.getStatusCode()).as("客户端参数问题不许冒成 5xx").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().code()).isEqualTo("E10001");
        assertThat(resp.getBody().message()).contains("请求参数不合法")
            .doesNotContain("不该走到这里的类型");
    }
}
