package com.bank.cutplan.adapter.web.task;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.cutplan.adapter.web.common.GlobalExceptionHandler;
import com.bank.cutplan.application.task.EditLockService;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.repository.EditLockHolder;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 编辑锁接口测试（T-S3-10，A-19 / A-20）。
 *
 * <p>重点锁两件事：一是 409 的响应体必须带 {@code data}（前端三列弹窗与行级提示全靠它），
 * 二是身份头要透传到服务层——缺了身份写操作就该被拒，不能在控制器里被悄悄放过。
 */
class TaskLockControllerTest {

    private EditLockService lockService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        lockService = mock(EditLockService.class);
        mockMvc = MockMvcBuilders
            .standaloneSetup(new TaskLockController(lockService))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    @DisplayName("A-19 获取锁：返回 TTL 与持有人，身份头透传到服务层")
    void acquireReturnsTtl() throws Exception {
        when(lockService.acquire(eq(7L), eq("1001"), eq("张三")))
            .thenReturn(new EditLockService.EditLockAcquired(
                7L, "1001", Instant.parse("2026-12-14T00:01:00Z"), 30L));

        mockMvc.perform(post("/api/v1/tasks/7/lock")
                .header("X-User-Id", "1001")
                .header("X-User-Name", "张三"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(jsonPath("$.data.taskPk").value(7))
            .andExpect(jsonPath("$.data.ownerId").value("1001"))
            .andExpect(jsonPath("$.data.ttlSeconds").value(30));
    }

    @Test
    @DisplayName("A-19 锁被他人持有：409 + data 带持有人与剩余秒数")
    void acquireConflictCarriesHolder() throws Exception {
        when(lockService.acquire(eq(7L), eq("1002"), eq("李四")))
            .thenThrow(new BusinessException(ErrorCode.E30221, "张三")
                .withData(new EditLockService.EditLockConflict("张三", "1001", 24L)));

        mockMvc.perform(post("/api/v1/tasks/7/lock")
                .header("X-User-Id", "1002")
                .header("X-User-Name", "李四"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("E30221"))
            .andExpect(jsonPath("$.data.holderName").value("张三"))
            .andExpect(jsonPath("$.data.holderId").value("1001"))
            .andExpect(jsonPath("$.data.remainingSeconds").value(24));
    }

    @Test
    @DisplayName("E-03 百分比编码的中文名先解码再入库（HTTP 头装不下原始中文）")
    void acquireDecodesPercentEncodedName() throws Exception {
        when(lockService.acquire(eq(7L), eq("1001"), eq("陈黎")))
            .thenReturn(new EditLockService.EditLockAcquired(
                7L, "1001", Instant.parse("2026-12-17T08:10:00Z"), 30L));

        mockMvc.perform(post("/api/v1/tasks/7/lock")
                .header("X-User-Id", "1001")
                .header("X-User-Name", "%E9%99%88%E9%BB%8E"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.ownerId").value("1001"));

        verify(lockService).acquire(eq(7L), eq("1001"), eq("陈黎"));
    }

    @Test
    @DisplayName("E-03 名字里本来带 % 或非法编码时原样传出，不把请求拦死")
    void acquireKeepsRawNameWhenDecodeFails() throws Exception {
        when(lockService.acquire(eq(7L), eq("1001"), eq("100%达成")))
            .thenReturn(new EditLockService.EditLockAcquired(
                7L, "1001", Instant.parse("2026-12-17T08:10:00Z"), 30L));

        mockMvc.perform(post("/api/v1/tasks/7/lock")
                .header("X-User-Id", "1001")
                .header("X-User-Name", "100%达成"))
            .andExpect(status().isOk());

        verify(lockService).acquire(eq(7L), eq("1001"), eq("100%达成"));
    }

    @Test
    @DisplayName("A-20 释放锁：返回是否确实由本人释放")
    void releaseReportsResult() throws Exception {
        when(lockService.release(eq(7L), eq("1001"))).thenReturn(true);

        mockMvc.perform(delete("/api/v1/tasks/7/lock").header("X-User-Id", "1001"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.released").value(true));
    }

    @Test
    @DisplayName("锁状态：无人持有时 locked=false，不返回持有人字段")
    void statusWhenFree() throws Exception {
        when(lockService.holder(eq(7L))).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/v1/tasks/7/lock").header("X-User-Id", "1001"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.locked").value(false))
            .andExpect(jsonPath("$.data.holderName").doesNotExist());
    }

    @Test
    @DisplayName("锁状态：他人持有时给出姓名，mine=false")
    void statusWhenHeldByOther() throws Exception {
        when(lockService.holder(eq(7L))).thenReturn(Optional.of(new EditLockHolder(
            7L, "1001", "张三", Instant.parse("2026-12-14T00:01:00Z"))));

        mockMvc.perform(get("/api/v1/tasks/7/lock").header("X-User-Id", "1002"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.locked").value(true))
            .andExpect(jsonPath("$.data.holderName").value("张三"))
            .andExpect(jsonPath("$.data.mine").value(false));
    }

    @Test
    @DisplayName("锁状态：自己持有时 mine=true，前端据此不进冲突提示")
    void statusWhenHeldBySelf() throws Exception {
        when(lockService.holder(eq(7L))).thenReturn(Optional.of(new EditLockHolder(
            7L, "1001", "张三", Instant.parse("2026-12-14T00:01:00Z"))));

        mockMvc.perform(get("/api/v1/tasks/7/lock").header("X-User-Id", "1001"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.mine").value(true));
    }

    @Test
    @DisplayName("批量锁状态：只回被占用的行，未占用的不出现在列表里")
    void batchStatusReturnsOnlyHeld() throws Exception {
        when(lockService.holder(eq(7L))).thenReturn(Optional.of(new EditLockHolder(
            7L, "1001", "张三", Instant.parse("2026-12-14T00:01:00Z"))));
        when(lockService.holder(eq(8L))).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/v1/tasks/locks")
                .param("taskPks", "7,8")
                .header("X-User-Id", "1002"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].taskPk").value(7))
            .andExpect(jsonPath("$.data[0].holderName").value("张三"))
            .andExpect(jsonPath("$.data[0].mine").value(false));
    }

    @Test
    @DisplayName("批量锁状态：不传 pks 时返回空列表，不报错")
    void batchStatusWithoutPks() throws Exception {
        mockMvc.perform(get("/api/v1/tasks/locks"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    @DisplayName("没有身份头时把 null 传下去，由服务层决定拒绝（E10002）")
    void acquireWithoutIdentityPassesNull() throws Exception {
        when(lockService.acquire(eq(7L), eq(null), eq(null)))
            .thenThrow(new BusinessException(ErrorCode.E10002));

        mockMvc.perform(post("/api/v1/tasks/7/lock"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("E10002"));

        verify(lockService).acquire(eq(7L), eq(null), eq(null));
    }
}
