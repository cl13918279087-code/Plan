package com.bank.cutplan.adapter.web.common;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/**
 * 上传超限的错误渲染（T-S5-05 / T-S5-06）。
 *
 * <p>回归的是压测实跑发现的问题：45MB 文件上传时容器抛
 * {@code MaxUploadSizeExceededException}，原来被兜成 500「系统繁忙」，
 * 用户只会反复重试同一个文件。现在必须回 413 + 明确的上限。
 */
class GlobalExceptionHandlerUploadTest {

    @Test
    @DisplayName("超限上传：413，且提示里带具体上限")
    void tooLargeUploadReturns413() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new UploadController())
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mockMvc.perform(post("/api/v1/plans/1/imports"))
            .andExpect(status().isPayloadTooLarge())
            .andExpect(jsonPath("$.code").value("E30606"))
            .andExpect(jsonPath("$.message").value("文件超过大小限制（32MB）"));
    }

    /** 总是抛超限异常的控制器（不去真的生成 45MB 文件）。 */
    @RestController
    static class UploadController {

        @PostMapping("/api/v1/plans/1/imports")
        public ApiResponse<String> upload() {
            throw new MaxUploadSizeExceededException(32L * 1024 * 1024);
        }
    }
}
