package com.bank.cutplan.adapter.web.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.plan.PlanViewService;
import com.bank.cutplan.application.plan.PlanViewView;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 切片 S-30c2：我的视图端点（列 / 保存覆盖 / 删除）。
 *
 * <p>钉死两类静默错：{@code criteria} 若被当作字符串收发，前端存进去的是
 * {@code "{\"a\":1}"}（带引号的字符串）而库里 ck 只认对象；{@code X-User-Id} 若被
 * 静默忽略成 0，所有人共用一份视图。
 */
class PlanViewControllerTest {

    private static final String BASE = "/api/v1/plans/7/views";

    private static MockMvc mvc(PlanViewService service) {
        return MockMvcBuilders.standaloneSetup(new PlanViewController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("GET：criteria 以 JSON 对象下发（不是带引号的字符串），X-User-Id 传给服务")
    void listRendersCriteriaAsObject() throws Exception {
        PlanViewService service = mock(PlanViewService.class);
        when(service.list(7L, 41L)).thenReturn(List.of(
            new PlanViewView(3L, "重点", "{\"keyword\":\"a\",\"status\":[\"TODO\"]}")));

        mvc(service).perform(get(BASE).header("X-User-Id", "41"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(jsonPath("$.data[0].id").value(3))
            .andExpect(jsonPath("$.data[0].name").value("重点"))
            .andExpect(jsonPath("$.data[0].criteria.keyword").value("a"))
            .andExpect(jsonPath("$.data[0].criteria.status[0]").value("TODO"));
        verify(service).list(7L, 41L);
    }

    @Test
    @DisplayName("GET：X-User-Id 缺失或非数字 → 传 0（由服务判 E10002），不静默换人")
    void listPassesZeroWhenHeaderMissing() throws Exception {
        PlanViewService service = mock(PlanViewService.class);
        when(service.list(eq(7L), anyLong())).thenReturn(List.of());

        mvc(service).perform(get(BASE)).andExpect(status().isOk());
        mvc(service).perform(get(BASE).header("X-User-Id", "abc")).andExpect(status().isOk());

        ArgumentCaptor<Long> owners = ArgumentCaptor.forClass(Long.class);
        verify(service, org.mockito.Mockito.times(2)).list(eq(7L), owners.capture());
        assertThat(owners.getAllValues()).containsExactly(0L, 0L);
    }

    @Test
    @DisplayName("POST：criteria 对象转 JSON 文本交给服务，响应再转回对象")
    void saveConvertsCriteriaBothWays() throws Exception {
        PlanViewService service = mock(PlanViewService.class);
        when(service.save(eq(7L), eq(41L), anyString(), anyString()))
            .thenReturn(new PlanViewView(9L, "重点", "{\"keyword\":\"a\"}"));

        mvc(service).perform(post(BASE).header("X-User-Id", "41")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"重点\",\"criteria\":{\"keyword\":\"a\"}}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(9))
            .andExpect(jsonPath("$.data.criteria.keyword").value("a"));

        ArgumentCaptor<String> criteria = ArgumentCaptor.forClass(String.class);
        verify(service).save(eq(7L), eq(41L), eq("重点"), criteria.capture());
        assertThat(criteria.getValue()).isEqualTo("{\"keyword\":\"a\"}");
    }

    @Test
    @DisplayName("POST：criteria 传字符串不硬转成对象，原样（带引号）交服务 → 领域按 E10001 拒")
    void saveDoesNotCoerceStringCriteria() throws Exception {
        PlanViewService service = mock(PlanViewService.class);
        when(service.save(eq(7L), eq(0L), anyString(), anyString()))
            .thenThrow(new BusinessException(ErrorCode.E10001, "视图条件必须是 JSON 对象"));

        mvc(service).perform(post(BASE).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"重点\",\"criteria\":\"abc\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));

        ArgumentCaptor<String> criteria = ArgumentCaptor.forClass(String.class);
        verify(service).save(eq(7L), eq(0L), eq("重点"), criteria.capture());
        assertThat(criteria.getValue()).isEqualTo("\"abc\"");
    }

    @Test
    @DisplayName("POST：criteria 缺失 → 传 null（领域报 E10001，不在适配层默认成 {}）")
    void savePassesNullWhenCriteriaMissing() throws Exception {
        PlanViewService service = mock(PlanViewService.class);
        when(service.save(eq(7L), eq(41L), anyString(), eq(null)))
            .thenThrow(new BusinessException(ErrorCode.E10001, "视图条件必须是 JSON 对象"));

        mvc(service).perform(post(BASE).header("X-User-Id", "41")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"重点\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
        verify(service).save(7L, 41L, "重点", null);
    }

    @Test
    @DisplayName("DELETE：按本人身份软删指定视图，返回 code 0")
    void deleteCallsServiceWithOwner() throws Exception {
        PlanViewService service = mock(PlanViewService.class);

        mvc(service).perform(delete(BASE + "/88").header("X-User-Id", "41"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"));
        verify(service).delete(7L, 88L, 41L);
    }

    @Test
    @DisplayName("DELETE：删别人的视图（服务 E10003）→ 403 原样透出，不吞成 200")
    void deleteRendersForbidden() throws Exception {
        PlanViewService service = mock(PlanViewService.class);
        doThrow(new BusinessException(ErrorCode.E10003, "删除该视图"))
            .when(service).delete(7L, 88L, 41L);

        mvc(service).perform(delete(BASE + "/88").header("X-User-Id", "41"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("E10003"));
    }

    @Test
    @DisplayName("GET：计划不存在（E20002）→ 404 透出；服务抛错时不编造空列表")
    void listRendersPlanNotFound() throws Exception {
        PlanViewService service = mock(PlanViewService.class);
        when(service.list(7L, 41L)).thenThrow(new BusinessException(ErrorCode.E20002));

        mvc(service).perform(get(BASE).header("X-User-Id", "41"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("E20002"));
    }

    @Test
    @DisplayName("POST：非法 JSON 请求体 → 400 而不是进服务后才炸 500")
    void saveRejectsMalformedJson() throws Exception {
        PlanViewService service = mock(PlanViewService.class);

        mvc(service).perform(post(BASE).header("X-User-Id", "41")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{not-json"))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
}
