package com.bank.cutplan.adapter.web.common;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 路由类错误的渲染（T-S5-06）。
 *
 * <p>回归的是冒烟实跑发现的问题：对只写接口发 GET，原来抛
 * {@code HttpRequestMethodNotSupportedException} 被兜成 500「系统繁忙」——
 * 既拉高了错误率、污染监控的 RED 指标，也让调用方以为是服务端故障而去重试。
 * 现在必须是 405（带 Allow 头），而不是 500。
 */
class GlobalExceptionHandlerRoutingTest {

    @Test
    @DisplayName("已存在路径用错方法：405 而不是 500，且带 Allow 头")
    void wrongMethodReturns405() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new WriteOnlyController())
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mockMvc.perform(get("/api/v1/tasks/1/dependencies"))
            .andExpect(status().isMethodNotAllowed())
            .andExpect(header().exists("Allow"))
            .andExpect(jsonPath("$.code").value("E10007"))
            .andExpect(jsonPath("$.message").value("请求方法不支持：GET"));
    }

    /** 只有 POST 的控制器，用于制造「方法不支持」。 */
    @RestController
    static class WriteOnlyController {

        @PostMapping("/api/v1/tasks/1/dependencies")
        public ApiResponse<String> add() {
            return ApiResponse.ok("ok", null);
        }
    }
}
