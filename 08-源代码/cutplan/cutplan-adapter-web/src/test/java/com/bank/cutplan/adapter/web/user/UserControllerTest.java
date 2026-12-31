package com.bank.cutplan.adapter.web.user;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.user.UserNameService;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.user.domain.AppUser;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 切片 S-39a2：用户姓名端点（批量取名 / 维护页分页 / 改名）。
 *
 * <p>钉死两类静默错：{@code IDs} 非法若被当成「查无此人」返回空表，界面会一律回落
 * {@code #编号} 而没人知道参数写错了；改名时 {@code X-User-Id} 若被静默忽略成 0，
 * 就变成一条无人认领的改名。
 */
class UserControllerTest {

    private static MockMvc mvc(UserNameService service) {
        return MockMvcBuilders.standaloneSetup(new UserController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("GET /names：原样把 ids 交服务，查不到的编号不出现；ids 非法 400 E10001")
    void namesEndpoint() throws Exception {
        UserNameService service = mock(UserNameService.class);
        when(service.names("1,2", 41L)).thenReturn(Map.of(1L, "张三"));
        when(service.names("1,x", 41L)).thenThrow(new BusinessException(ErrorCode.E10001, "ids 含非法编号：x"));

        mvc(service).perform(get("/api/v1/users/names").header("X-User-Id", "41").param("ids", "1,2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(jsonPath("$.data.1").value("张三"))
            .andExpect(jsonPath("$.data.2").doesNotExist());

        mvc(service).perform(get("/api/v1/users/names").header("X-User-Id", "41").param("ids", "1,x"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
    }

    @Test
    @DisplayName("GET /：缺省 page=1&size=50；响应带 total/page/size 与来源")
    void listEndpoint() throws Exception {
        UserNameService service = mock(UserNameService.class);
        when(service.list(anyInt(), anyInt(), eq(41L))).thenReturn(new UserNameService.UserPage(
            List.of(AppUser.restore(9L, "王五", AppUser.SOURCE_MANUAL)), 3, 1, 50));

        mvc(service).perform(get("/api/v1/users").header("X-User-Id", "41"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(3))
            .andExpect(jsonPath("$.data.page").value(1))
            .andExpect(jsonPath("$.data.size").value(50))
            .andExpect(jsonPath("$.data.items[0].userId").value(9))
            .andExpect(jsonPath("$.data.items[0].userName").value("王五"))
            .andExpect(jsonPath("$.data.items[0].source").value("MANUAL"));
        verify(service).list(1, 50, 41L);

        // 越界由服务判 E10001，控制器不夹紧
        when(service.list(eq(0), anyInt(), eq(41L))).thenThrow(new BusinessException(ErrorCode.E10001, "page 必须从 1 开始：0"));
        mvc(service).perform(get("/api/v1/users").header("X-User-Id", "41").param("page", "0"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("E10001"));
    }

    @Test
    @DisplayName("S-87 取名与列表：X-User-Id 传给服务；缺头/非数字退 0，服务判 E10002 透 401")
    void queryEndpointsPassOperatorAndRejectAnonymous() throws Exception {
        UserNameService service = mock(UserNameService.class);
        when(service.names(null, 0L)).thenThrow(new BusinessException(ErrorCode.E10002));
        when(service.list(1, 50, 0L)).thenThrow(new BusinessException(ErrorCode.E10002));

        mvc(service).perform(get("/api/v1/users/names"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("E10002"));
        mvc(service).perform(get("/api/v1/users/names").header("X-User-Id", "abc"))
            .andExpect(status().isUnauthorized());
        mvc(service).perform(get("/api/v1/users"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("E10002"));
        // 缺头与非数字两路都退 0 交服务（服务按未认证拒）
        verify(service, org.mockito.Mockito.times(2)).names(null, 0L);
        verify(service).list(1, 50, 0L);
    }

    @Test
    @DisplayName("PUT /{id}：X-User-Id 作为操作人传给服务；缺头或非数字退 0 由服务判 E10002")
    void renameEndpoint() throws Exception {
        UserNameService service = mock(UserNameService.class);
        when(service.rename(7L, "新名", 41L))
            .thenReturn(AppUser.restore(7L, "新名", AppUser.SOURCE_MANUAL));
        when(service.rename(7L, "新名", 0L)).thenThrow(new BusinessException(ErrorCode.E10002));

        mvc(service).perform(put("/api/v1/users/7").header("X-User-Id", " 41 ")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"新名\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.userId").value(7))
            .andExpect(jsonPath("$.data.userName").value("新名"))
            .andExpect(jsonPath("$.data.source").value("MANUAL"));
        verify(service).rename(7L, "新名", 41L);

        // 缺操作人头：401 E10002，不能当成编号 0 的匿名改名
        mvc(service).perform(put("/api/v1/users/7")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"新名\"}"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("E10002"));
        // 非数字头同样退 0（不 500）
        mvc(service).perform(put("/api/v1/users/7").header("X-User-Id", "abc")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"新名\"}"))
            .andExpect(status().isUnauthorized());
    }
}
