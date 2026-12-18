package com.bank.cutplan.adapter.web.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

/**
 * 业务异常渲染：状态码跟着 ErrorCode 走，data 必须原样带回。
 *
 * <p>409 冲突只回一句「请刷新后重试」等于把活推回前端——前端要弹三列对比
 * （我的值 / 他的值 / 服务端当前值），拿不到当前值就只能再查一次，
 * 还可能查到更晚的版本，用户点确认时又撞一次。
 */
@DisplayName("GlobalExceptionHandler · 业务异常渲染")
class GlobalExceptionHandlerBusinessTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();
    private final MockHttpServletRequest req = new MockHttpServletRequest("PUT", "/api/v1/tasks/5005");

    @Test
    @DisplayName("4xx 业务异常：状态码取自 ErrorCode，data 为空时字段是 null 而不是丢字段")
    void clientErrorKeepsStatusFromCode() {
        ResponseEntity<ApiResponse<Object>> resp = handler.handleBusiness(
            new BusinessException(ErrorCode.E10003, "编辑"), req);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().code()).isEqualTo("E10003");
        assertThat(resp.getBody().message()).as("占位符要填掉，不能漏出 {0}").doesNotContain("{0}")
            .contains("编辑");
        assertThat(resp.getBody().data()).isNull();
    }

    @Test
    @DisplayName("5xx 业务异常走 ERROR 日志分支，但响应仍是一句人话（不带堆栈/内部串）")
    void serverErrorIsRenderedAsPlainMessage() {
        ResponseEntity<ApiResponse<Object>> resp = handler.handleBusiness(
            new BusinessException(ErrorCode.E30207, "父任务缺失"), req);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(resp.getBody().code()).isEqualTo("E30207");
        assertThat(resp.getBody().message()).contains("父任务缺失").doesNotContain("Exception");
    }

    @Test
    @DisplayName("冲突上下文（data）原样透传：前端靠它渲染三列对比")
    void conflictDataIsPassedThrough() {
        Map<String, Object> ctx = Map.of("serverVersion", 7, "serverTitle", "联调计划");

        ResponseEntity<ApiResponse<Object>> resp = handler.handleBusiness(
            new BusinessException(ErrorCode.E30205, 8L).withData(ctx), req);

        assertThat(resp.getBody().data()).isEqualTo(ctx);
    }
}