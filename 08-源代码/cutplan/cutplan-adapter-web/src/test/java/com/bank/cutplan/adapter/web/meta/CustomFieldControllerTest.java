package com.bank.cutplan.adapter.web.meta;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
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
import com.bank.cutplan.application.meta.CustomFieldCommand;
import com.bank.cutplan.application.meta.CustomFieldService;
import com.bank.cutplan.application.meta.CustomFieldView;
import com.bank.cutplan.meta.domain.model.CustomFieldType;
import com.bank.cutplan.meta.domain.model.CustomFieldValidation;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 切片 S-18c：自定义字段端点（列清单 / 新建 / 软删）。
 *
 * <p>钉死两类静默错：未知 {@code fieldType} 若被默认成 TEXT 会悄悄建错列；
 * {@code validation} 里自相矛盾的配置若不拦，会等到任务录入时才炸成 500。
 */
class CustomFieldControllerTest {

    private static MockMvc mvc(CustomFieldService service) {
        return MockMvcBuilders.standaloneSetup(new CustomFieldController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    private static final String BASE = "/api/v1/plans/7/custom-fields";

    @Test
    @DisplayName("GET 列表：按服务返回顺序透出 id/fieldKey/fieldType/validation/sortNo")
    void listExposesFields() throws Exception {
        CustomFieldService service = mock(CustomFieldService.class);
        when(service.list(7L)).thenReturn(List.of(new CustomFieldView(21L, 7L, "owner", "负责人",
            "TEXT", new CustomFieldValidation(true, 1, 20, null, null, null, List.of()), 0)));

        mvc(service).perform(get(BASE))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(jsonPath("$.data[0].id").value(21))
            .andExpect(jsonPath("$.data[0].fieldKey").value("owner"))
            .andExpect(jsonPath("$.data[0].fieldType").value("TEXT"))
            .andExpect(jsonPath("$.data[0].validation.required").value(true))
            .andExpect(jsonPath("$.data[0].validation.maxLength").value(20))
            .andExpect(jsonPath("$.data[0].sortNo").value(0));
    }

    @Test
    @DisplayName("POST 新建：fieldType 与 validation 逐项映射到命令，X-User-Id 缺省为 0")
    void createMapsRequestToCommand() throws Exception {
        CustomFieldService service = mock(CustomFieldService.class);
        when(service.create(eq(7L), any(CustomFieldCommand.class), anyLong()))
            .thenReturn(new CustomFieldView(31L, 7L, "budget", "预算", "NUMBER",
                CustomFieldValidation.NONE, 3));

        mvc(service).perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content("""
            {"fieldKey":"budget","fieldName":"预算","fieldType":"NUMBER",
             "validation":{"required":true,"minimum":0,"maximum":100.50,"pattern":"^\\\\d+$"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(31));

        ArgumentCaptor<CustomFieldCommand> captor = ArgumentCaptor.forClass(CustomFieldCommand.class);
        verify(service).create(eq(7L), captor.capture(), eq(0L));
        CustomFieldCommand command = captor.getValue();
        org.assertj.core.api.Assertions.assertThat(command.fieldKey()).isEqualTo("budget");
        org.assertj.core.api.Assertions.assertThat(command.fieldType())
            .isEqualTo(CustomFieldType.NUMBER);
        org.assertj.core.api.Assertions.assertThat(command.validation().required()).isTrue();
        org.assertj.core.api.Assertions.assertThat(command.validation().maximum())
            .isEqualByComparingTo(new BigDecimal("100.50"));
        org.assertj.core.api.Assertions.assertThat(command.validation().minimum())
            .isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("POST 新建：未知 fieldType → 400 E30505，不回落成 TEXT 也不调用服务")
    void createRejectsUnknownFieldType() throws Exception {
        CustomFieldService service = mock(CustomFieldService.class);

        mvc(service).perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content("""
            {"fieldKey":"budget","fieldName":"预算","fieldType":"TEXT_AREA"}
            """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E30505"))
            .andExpect(jsonPath("$.message").value("自定义字段配置非法：未知字段类型：TEXT_AREA"));
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("POST 新建：validation 自相矛盾（minLength>maxLength）→ 400 E30505，不调用服务")
    void createRejectsContradictoryValidation() throws Exception {
        CustomFieldService service = mock(CustomFieldService.class);

        mvc(service).perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content("""
            {"fieldKey":"owner","fieldName":"负责人","fieldType":"TEXT",
             "validation":{"minLength":5,"maxLength":2}}
            """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E30505"));
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("DELETE：被公式列引用 → 409 E30507 且消息点名公式列")
    void deleteBlockedByFormulaReference() throws Exception {
        CustomFieldService service = mock(CustomFieldService.class);
        doThrow(new BusinessException(ErrorCode.E30507, "cost 被公式列引用：amount"))
            .when(service).delete(7L, 21L, 4L);

        mvc(service).perform(delete(BASE + "/21").header("X-User-Id", " 4 "))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("E30507"))
            .andExpect(jsonPath("$.message").value("字段被公式列引用，不能删除：cost 被公式列引用：amount"));
        verify(service).delete(7L, 21L, 4L);
    }

    @Test
    @DisplayName("DELETE：成功返回 code=0 的空 data")
    void deleteSucceeds() throws Exception {
        CustomFieldService service = mock(CustomFieldService.class);

        mvc(service).perform(delete(BASE + "/21"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"));
        verify(service).delete(7L, 21L, 0L);
    }
}
