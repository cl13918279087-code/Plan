package com.bank.cutplan.adapter.web.common;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 全局异常处理器的失败审计接线（T-S4-07）。
 *
 * <p>失败审计必须真的被触发，否则「失败也有审计」只是文档上的一句话。
 */
class GlobalExceptionHandlerFailureAuditTest {

    @Test
    @DisplayName("业务异常被拒时补写一条失败审计")
    void businessExceptionTriggersFailureAudit() throws Exception {
        FailureAuditRecorder recorder = mock(FailureAuditRecorder.class);
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        handler.setFailureAudit(recorder);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new FailingController())
            .setControllerAdvice(handler)
            .build();

        mockMvc.perform(get("/api/v1/plans/1024/baselines").header("X-User-Id", "1001"))
            .andExpect(status().isConflict());

        verify(recorder).record(any(), eq("1001"), eq(ErrorCode.E30220), anyString());
    }

    @Test
    @DisplayName("没装失败审计记录器时不报错（控制器契约测试用 new 出来的处理器）")
    void worksWithoutRecorder() throws Exception {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new FailingController())
            .setControllerAdvice(handler)
            .build();

        mockMvc.perform(get("/api/v1/plans/1024/baselines"))
            .andExpect(status().isConflict());
    }

    /** 总是抛业务异常的控制器。 */
    @RestController
    static class FailingController {

        @GetMapping("/api/v1/plans/1024/baselines")
        public ApiResponse<String> boom() {
            throw new BusinessException(ErrorCode.E30220);
        }
    }
}
