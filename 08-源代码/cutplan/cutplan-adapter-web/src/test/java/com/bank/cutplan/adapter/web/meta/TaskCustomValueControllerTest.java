package com.bank.cutplan.adapter.web.meta;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.meta.CustomFieldValueService;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 切片 S-18c2：任务自定义字段取值端点（读 / 录入）。
 *
 * <p>钉死两点：空请求体不能当成「把值全清空」放过去；{@code X-User-Id} 解析失败时
 * 必须是 0（不写审计）而不是把脏字符串传进服务层。
 */
class TaskCustomValueControllerTest {

    private static final String BASE = "/api/v1/plans/7/tasks/9001/custom-values";

    private static MockMvc mvc(CustomFieldValueService service) {
        return MockMvcBuilders.standaloneSetup(new TaskCustomValueController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("GET：透出服务返回的取值对象")
    void listReturnsValues() throws Exception {
        CustomFieldValueService service = mock(CustomFieldValueService.class);
        when(service.list(7L, 9001L)).thenReturn(Map.of("amount", 12, "owner", "张三"));

        mvc(service).perform(get(BASE))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(jsonPath("$.data.amount").value(12))
            .andExpect(jsonPath("$.data.owner").value("张三"));
    }

    @Test
    @DisplayName("PUT：请求体原样传给服务，X-User-Id 解析为操作人，回显合并结果")
    void savePassesBodyAndOperator() throws Exception {
        CustomFieldValueService service = mock(CustomFieldValueService.class);
        when(service.save(eq(7L), eq(9001L), anyMap(), eq(88L)))
            .thenReturn(Map.of("amount", 12));

        mvc(service).perform(put(BASE)
                .header("X-User-Id", "88")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":12}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.amount").value(12));

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<Map<String, Object>> captor =
            org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(service).save(eq(7L), eq(9001L), captor.capture(), eq(88L));
        org.assertj.core.api.Assertions.assertThat(captor.getValue()).containsEntry("amount", 12);
    }

    @Test
    @DisplayName("PUT：空请求体报 E30506，不进服务层（不能当成「全部清空」）")
    void saveRejectsMissingBody() throws Exception {
        CustomFieldValueService service = mock(CustomFieldValueService.class);

        mvc(service).perform(put(BASE).contentType(MediaType.APPLICATION_JSON))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E30506"));
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("PUT：X-User-Id 非数字退化为 0（不写审计），服务端校验错误原样透出")
    void saveWithBadUserIdAndValidationError() throws Exception {
        CustomFieldValueService service = mock(CustomFieldValueService.class);
        when(service.save(eq(7L), eq(9001L), anyMap(), eq(0L)))
            .thenThrow(new BusinessException(ErrorCode.E30506, "amount：应为数值"));

        mvc(service).perform(put(BASE)
                .header("X-User-Id", "abc")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":\"x\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E30506"));
        verify(service).save(eq(7L), eq(9001L), anyMap(), eq(0L));
    }

    @Test
    @DisplayName("PUT：未带 X-User-Id 时操作人为 0（不写审计），不报错")
    void saveWithoutUserHeader() throws Exception {
        CustomFieldValueService service = mock(CustomFieldValueService.class);
        when(service.save(eq(7L), eq(9001L), anyMap(), eq(0L))).thenReturn(Map.of());

        mvc(service).perform(put(BASE)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"a\":\"b\"}"))
            .andExpect(status().isOk());
        verify(service).save(eq(7L), eq(9001L), anyMap(), eq(0L));
    }

    @Test
    @DisplayName("GET：任务不属于本计划时 404 E30222")
    void listUnknownTask() throws Exception {
        CustomFieldValueService service = mock(CustomFieldValueService.class);
        when(service.list(anyLong(), anyLong()))
            .thenThrow(new BusinessException(ErrorCode.E30222));

        mvc(service).perform(get(BASE))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("E30222"));
    }
}