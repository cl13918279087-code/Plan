package com.bank.cutplan.adapter.web.task;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.TaskStatus;
import com.bank.cutplan.task.domain.query.TaskGroup;
import com.bank.cutplan.task.domain.query.TaskQueryCriteria;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 列表接口查询参数 → {@link TaskQueryCriteria}（需求 V2.0 · 4.17.1~4.17.3，切片 S-06c）。
 *
 * <p>为什么用 {@code Map<String,String>} 收参再自己解析：这个端点要接 12 个可选参数，
 * 写成 12 个 {@code @RequestParam} 既超 checkstyle 参数上限，又让「没传」和「传了空串」
 * 分不清——而「一个参数都没传」必须是旧的全量行为。Map 收参后这个判断只有一处。
 *
 * <p>任何解析失败一律 E10001 并点名参数：静默忽略会把用户设的筛选当成没设，
 * 页面照样出数据，只是多了一半行——这种错没人会报。
 */
final class TaskListQueryParser {

    /** 认识的参数名（其余忽略，交给 Spring 的其他用途或前端缓存参数）。 */
    static final List<String> KNOWN = List.of("status", "ownerId", "stageId", "milestone",
        "timeLocked", "critical", "startFrom", "startTo", "deadlineFrom", "deadlineTo",
        "keyword", "sort", "page", "size", "groupBy", "groupFieldKey", "cfKey", "cfValue");

    /** 关键词长度上限：与前端输入框 maxlength 同数量级，过长只会拖慢全表扫描。 */
    static final int KEYWORD_MAX = 100;

    private TaskListQueryParser() {
    }

    /** 是否有任一已知参数：没有则走旧的全量响应（兼容旧客户端）。 */
    static boolean hasAny(Map<String, String> params) {
        if (params == null || params.isEmpty()) {
            return false;
        }
        for (String key : KNOWN) {
            String v = params.get(key);
            if (v != null && !v.isBlank()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 解析全部筛选/排序/分页参数。
     *
     * @param params 查询参数（可含无关键，忽略）
     * @return 条件对象；调用前应已确认 {@link #hasAny} 为 true
     */
    static TaskQueryCriteria parse(Map<String, String> params) {
        TaskQueryCriteria.Filters filters = new TaskQueryCriteria.Filters(
            statuses(params.get("status")),
            parseLong("ownerId", params.get("ownerId")),
            parseLong("stageId", params.get("stageId")),
            parseBool("milestone", params.get("milestone")),
            parseBool("timeLocked", params.get("timeLocked")),
            parseBool("critical", params.get("critical")),
            new TaskQueryCriteria.Range(parseInstant("startFrom", params.get("startFrom")),
                parseInstant("startTo", params.get("startTo"))),
            new TaskQueryCriteria.Range(parseInstant("deadlineFrom", params.get("deadlineFrom")),
                parseInstant("deadlineTo", params.get("deadlineTo"))));
        TaskQueryCriteria criteria = new TaskQueryCriteria(filters, sort(params.get("sort")),
            page(params), keyword(params.get("keyword")));
        return attachCustomField(criteria, params.get("cfKey"), params.get("cfValue"));
    }

    /**
     * 自定义字段筛选（S-36a，4.17.1）：{@code cfKey} 必填，{@code cfValue} 可缺省（只要求该列有值）。
     *
     * <p>三个静默坑：只给 cfValue 不给 cfKey 必须报错（否则条件被丢，页面照常出全部行）；
     * 列键超 50 / 值超 100 报 E10001 而不是截断（截断当“没搜到”同样静默）；
     * 两个参数都空即不筛。
     */
    private static TaskQueryCriteria attachCustomField(TaskQueryCriteria criteria, String rawKey,
                                                       String rawValue) {
        String key = rawKey == null ? "" : rawKey.trim();
        String value = rawValue == null ? "" : rawValue.trim();
        if (key.isEmpty() && value.isEmpty()) {
            return criteria;
        }
        if (key.isEmpty()) {
            throw bad("cfKey", value.substring(0, Math.min(10, value.length())) + "…");
        }
        if (key.length() > TaskQueryCriteria.CustomFieldFilter.MAX_KEY_LENGTH) {
            throw bad("cfKey", key.substring(0, 10) + "…");
        }
        if (value.length() > TaskQueryCriteria.CustomFieldFilter.MAX_VALUE_LENGTH) {
            throw bad("cfValue", value.substring(0, 10) + "…");
        }
        return criteria.withCustomField(key, value.isEmpty() ? null : value);
    }

    /**
     * 状态多选：逗号分隔，空白项丢弃；全空等同不限。
     *
     * <p>取值必须命中 {@link TaskStatus} 枚举（大小写不敏感，归一化为枚举名）：
     * 拼错的状态值若原样进 {@code status IN (…)} 只会静默返回空表，用户以为「没有任务」（L-95）。
     */
    private static List<String> statuses(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String part : raw.split(",")) {
            String s = part.trim();
            if (!s.isEmpty()) {
                out.add(status(s));
            }
        }
        return out;
    }

    private static String status(String value) {
        try {
            return TaskStatus.valueOf(value.toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException ex) {
            throw bad("status", value);
        }
    }

    /**
     * 关键词：去首尾空白，空串等同不限，超长报 E10001 点名参数。
     *
     * <p>不做转义处理：服务端用 {@code position()} 定位而不是 LIKE，用户输入的
     * {@code %} / {@code _} 是普通字符（否则搜「100%」会命中全部）。
     */
    private static String keyword(String raw) {
        if (raw == null) {
            return null;
        }
        String v = raw.trim();
        if (v.isEmpty()) {
            return null;
        }
        if (v.length() > KEYWORD_MAX) {
            throw bad("keyword", v.substring(0, 10) + "…");
        }
        return v;
    }

    private static Long parseLong(String name, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(raw.trim());
        } catch (NumberFormatException ex) {
            throw bad(name, raw);
        }
    }

    /** 布尔三态：null/空=不限，只有明确的 true/false 才收紧（不把 "1"/"yes" 猜测成 true）。 */
    private static Boolean parseBool(String name, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(v)) {
            return Boolean.TRUE;
        }
        if ("false".equals(v)) {
            return Boolean.FALSE;
        }
        throw bad(name, raw);
    }

    /** 时间：接受 ISO 瞬时（带 Z）或带偏移的时间；不带时区的一律拒绝（时区歧义宁可报错）。 */
    private static Instant parseInstant(String name, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.trim();
        try {
            return Instant.parse(v);
        } catch (DateTimeParseException ignored) {
            // 再试带偏移的写法（前端常发 +08:00）
        }
        try {
            return OffsetDateTime.parse(v).toInstant();
        } catch (DateTimeParseException ex) {
            throw bad(name, raw);
        }
    }

    /**
     * 分组维度（需求 4.17.3，切片 S-06d2）：{@code groupBy=stage|owner|status}，
     * 大小写不敏感；不传返回 null（不分组，响应不含 {@code groups}）。
     *
     * <p>拼错必须 E10001：静默当作「不分组」会让页面既不报错也没有分组头，
     * 用户只会以为功能没上线（与 L-95 同类）。
     *
     * @param raw 原文
     * @return 分组维度；未传为 null
     */
    static TaskGroup.GroupBy groupBy(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return TaskGroup.GroupBy.parse(raw);
        } catch (IllegalArgumentException ex) {
            throw bad("groupBy", raw);
        }
    }

    /**
     * 分组规格（S-40，需求 4.17.3 第 4 维度）：{@code groupBy=stage|owner|status} 或
     * {@code groupBy=customField&groupFieldKey=<列键>}。
     *
     * @param groupBy 分组维度
     * @param fieldKey 自定义字段列键；非自定义维度恒为 null
     */
    record GroupSpec(TaskGroup.GroupBy groupBy, String fieldKey) {
    }

    /**
     * 解析分组规格。
     *
     * <p>自定义字段维度要求在 {@code groupBy=customField}（大小写不敏感，也接受
     * {@code custom}/{@code custom_field}）的同时给 {@code groupFieldKey}：
     * 只给维度不给列键、或列键超长，一律 E10001——静默成「不分组」会让用户
     * 以为分组功能没生效。
     *
     * @param params 全部查询参数
     * @return 分组规格；未传 {@code groupBy} 返回 null
     */
    static GroupSpec groupSpec(Map<String, String> params) {
        String raw = params == null ? null : params.get("groupBy");
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        if ("CUSTOM".equals(norm) || "CUSTOM_FIELD".equals(norm) || "CUSTOMFIELD".equals(norm)) {
            String key = params.get("groupFieldKey");
            String trimmed = key == null ? null : key.trim();
            if (trimmed == null || trimmed.isEmpty()
                || trimmed.length() > TaskQueryCriteria.CustomFieldFilter.MAX_KEY_LENGTH) {
                throw bad("groupFieldKey", key);
            }
            return new GroupSpec(TaskGroup.GroupBy.CUSTOM_FIELD, trimmed);
        }
        return new GroupSpec(groupBy(raw), null);
    }

    /**
     * 排序：{@code sort=start:desc,duration:asc}；只写字段名默认升序。
     * 字段名走 {@link TaskQueryCriteria.Field} 白名单，未知即 E10001（不静默退回 WBS 序）。
     */
    private static List<TaskQueryCriteria.SortSpec> sort(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<TaskQueryCriteria.SortSpec> out = new ArrayList<>();
        for (String part : raw.split(",")) {
            String item = part.trim();
            if (item.isEmpty()) {
                continue;
            }
            String[] kv = item.split(":", -1);
            if (kv.length > 2) {
                throw bad("sort", raw);
            }
            TaskQueryCriteria.Field field = field(kv[0].trim());
            boolean desc = kv.length == 2 && direction(kv[1].trim());
            if (kv.length == 2 && !desc && !"asc".equalsIgnoreCase(kv[1].trim())) {
                throw bad("sort", raw);
            }
            out.add(new TaskQueryCriteria.SortSpec(field, desc));
        }
        return out;
    }

    private static boolean direction(String v) {
        return "desc".equalsIgnoreCase(v);
    }

    private static TaskQueryCriteria.Field field(String name) {
        try {
            return TaskQueryCriteria.Field.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw bad("sort", name);
        }
    }

    /** 分页：只传 page 不传 size 视为不分页（size 是分页开关，避免「以为分了页」。 */
    private static TaskQueryCriteria.Page page(Map<String, String> params) {
        Integer p = parseInt("page", params.get("page"));
        Integer s = parseInt("size", params.get("size"));
        if (s == null || s <= 0) {
            return TaskQueryCriteria.Page.unpaged();
        }
        return new TaskQueryCriteria.Page(p == null ? 1 : p, s);
    }

    private static Integer parseInt(String name, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(raw.trim());
        } catch (NumberFormatException ex) {
            throw bad(name, raw);
        }
    }

    private static BusinessException bad(String name, String value) {
        return new BusinessException(ErrorCode.E10001, "参数 " + name + " 不合法：" + value);
    }
}
