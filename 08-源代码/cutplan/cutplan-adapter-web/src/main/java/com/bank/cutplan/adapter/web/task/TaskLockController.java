package com.bank.cutplan.adapter.web.task;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.application.task.EditLockService;
import com.bank.cutplan.task.domain.repository.EditLockHolder;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 编辑锁接口（T-S3-10：A-19 获取 / A-20 释放，另加一个状态查询）。
 *
 * <p>锁的语义见设计 §8.3：TTL 30s、前端每 10s 续期、释放要校验持有者。
 * 已被他人持有时接口返回 409（E30221），响应体带上持有人与剩余秒数，
 * 前端据此渲染行级提示「张三正在编辑」——**不弹窗**（设计 §9.5）。
 *
 * <p>状态查询（GET）不在设计接口表里，是为「行级提示」补的：光有获取接口的话，
 * 只有点开编辑才知道别人在改，树上还是一切正常的样子。
 */
@RestController
@RequestMapping("/api/v1")
public class TaskLockController {

    private final EditLockService lockService;

    public TaskLockController(EditLockService lockService) {
        this.lockService = lockService;
    }

    /** A-19：获取编辑锁。 */
    @PostMapping("/tasks/{taskPk}/lock")
    public ApiResponse<Object> acquire(@PathVariable Long taskPk,
                                       @RequestHeader(value = "X-User-Id", required = false) String userId,
                                       @RequestHeader(value = "X-User-Name", required = false) String userName) {
        EditLockService.EditLockAcquired acquired =
            lockService.acquire(taskPk, userId, decodeName(userName));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskPk", acquired.taskPk());
        body.put("ownerId", acquired.ownerId());
        body.put("expiresAt", acquired.expiresAt());
        body.put("ttlSeconds", acquired.ttlSeconds());
        return ApiResponse.ok(body, TraceIdFilter.current());
    }

    /**
     * X-User-Name 是 HTTP 头，而 HTTP 头按 RFC 只能用 latin-1，**装不下原始中文**。
     * 网关实际做法是 URL 编码（UTF-8 percent-encoded）后传入，如「陈黎」→
     * {@code %E9%99%88%E9%BB%8E}。
     *
     * <p>不加解码就会把百分号串直接拼进提示语，用户看到的是
     * 「%E9%99%88%E9%BB%8E 正在编辑该任务」——2026-12-17 E-03 双身份实测撞出来的。
     *
     * <p>解码失败（名字里本来就有 `%`）就原样返回，不因为是脏头而拒请求：
     * 显示名只是提示，不能因为它把编辑能力拦死。
     */
    static String decodeName(String raw) {
        if (raw == null || raw.isBlank() || raw.indexOf('%') < 0) {
            return raw;
        }
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return raw;
        }
    }

    /** A-20：释放编辑锁。 */
    @DeleteMapping("/tasks/{taskPk}/lock")
    public ApiResponse<Object> release(@PathVariable Long taskPk,
                                       @RequestHeader(value = "X-User-Id", required = false) String userId) {
        boolean released = lockService.release(taskPk, userId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskPk", taskPk);
        body.put("released", released);
        return ApiResponse.ok(body, TraceIdFilter.current());
    }

    /**
     * 批量锁状态：树行提示用。
     *
     * <p>为什么加批量：树可能同时显示几百行，一行一个 GET 会打出几百个请求，
     * 前端还要每 10s 轮一次。这里收口成一个请求，前端只传当前可见的 pks。
     * 只回**被占用的行**（没锁的行不必出现，省带宽也省前端判断）。
     */
    @GetMapping("/tasks/locks")
    public ApiResponse<List<Map<String, Object>>> batchStatus(
            @RequestParam(value = "taskPks", required = false) String taskPks,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        List<Map<String, Object>> body = new ArrayList<>();
        if (taskPks == null || taskPks.isBlank()) {
            return ApiResponse.ok(body, TraceIdFilter.current());
        }
        for (String raw : taskPks.split(",")) {
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            Long pk;
            try {
                pk = Long.valueOf(trimmed);
            } catch (NumberFormatException e) {
                continue;
            }
            Optional<EditLockHolder> holder = lockService.holder(pk);
            holder.ifPresent(h -> {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("taskPk", pk);
                row.put("holderName", h.displayName());
                row.put("holderId", h.ownerId());
                row.put("expiresAt", h.expiresAt());
                row.put("mine", userId != null && userId.equals(h.ownerId()));
                body.add(row);
            });
        }
        return ApiResponse.ok(body, TraceIdFilter.current());
    }

    /** 锁状态查询：给行级提示用。没有锁时返回 locked=false；任务不存在返回 404。 */
    @GetMapping("/tasks/{taskPk}/lock")
    public ApiResponse<Object> status(@PathVariable Long taskPk,
                                      @RequestHeader(value = "X-User-Id", required = false) String userId) {
        lockService.assertTaskExists(taskPk);
        Optional<EditLockHolder> holder = lockService.holder(taskPk);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskPk", taskPk);
        body.put("locked", holder.isPresent());
        holder.ifPresent(h -> {
            body.put("holderName", h.displayName());
            body.put("holderId", h.ownerId());
            body.put("expiresAt", h.expiresAt());
            body.put("mine", userId != null && userId.equals(h.ownerId()));
        });
        return ApiResponse.ok(body, TraceIdFilter.current());
    }
}
