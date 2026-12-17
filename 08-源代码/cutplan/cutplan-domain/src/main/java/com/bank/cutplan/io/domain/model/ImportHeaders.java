package com.bank.cutplan.io.domain.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 表头归一与字段匹配（T-S4-04，设计 §5.9.3 第 1 步）。
 *
 * <p>表头归一规则：去空白 → 去括号（含全角括号）→ 英文转小写。
 * 「计划开始（工作日）」与「计划开始(工作日)」要能认成同一个表头，
 * 否则业务方改个括号就得重配映射。
 *
 * <p>必填列缺失时整体拒绝（E30601），不进入逐行解析：
 * 缺了关键列的行解析出来也没有意义，
 * 逐行报错反而会让业务方以为「只有几行有问题」。
 */
public final class ImportHeaders {

    /** 必填字段：缺任何一个都整体拒绝。 */
    public static final List<String> REQUIRED_FIELDS = List.of("task_id", "name");

    /** 字段 → 可接受的表头写法（归一后比较）。 */
    private static final Map<String, List<String>> ALIASES = buildAliases();

    private ImportHeaders() {
    }

    /**
     * 归一表头文字。
     *
     * @param raw 原始表头
     * @return 归一后的文字
     */
    public static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.trim();
        // 去括号及其内容：全角括号也一并去掉
        text = text.replaceAll("[（(【\\[].*?[)）】\\]]", "");
        // 去所有空白（半角与全角）
        text = text.replaceAll("[\\s\\u3000]+", "");
        return text.toLowerCase(Locale.ROOT);
    }

    /**
     * 把表头行匹配成「列下标 → 字段名」。
     *
     * <p>用列下标而不是表头文字：表头可能重复（「名称」出现两次），
     * 文字会歧义，下标不会。
     *
     * @param headers 表头文字（按列顺序）
     * @return 列下标 → 字段名；匹配不上的列不出现
     */
    public static Map<Integer, String> match(List<String> headers) {
        Map<Integer, String> result = new LinkedHashMap<>();
        if (headers == null) {
            return result;
        }
        for (int i = 0; i < headers.size(); i++) {
            String normalized = normalize(headers.get(i));
            if (normalized.isEmpty() || result.containsValue(normalized)) {
                continue;
            }
            String field = fieldOf(normalized);
            if (field != null && !result.containsValue(field)) {
                result.put(i, field);
            }
        }
        return result;
    }

    /**
     * 找出缺失的必填字段。
     *
     * @param headerMap 列下标 → 字段名
     * @return 缺失的必填字段；都齐了返回空列表
     */
    public static List<String> missingRequired(Map<Integer, String> headerMap) {
        return REQUIRED_FIELDS.stream()
            .filter(field -> !headerMap.containsValue(field))
            .toList();
    }

    /** 按别名表反查字段名。 */
    private static String fieldOf(String normalizedHeader) {        for (Map.Entry<String, List<String>> entry : ALIASES.entrySet()) {
            for (String alias : entry.getValue()) {
                if (normalize(alias).equals(normalizedHeader)) {
                    return entry.getKey();
                }
            }
        }
        return null;
    }

    /**
     * 字段的中文叫法，用于给用户看的文案。
     *
     * <p>E30601 的文案直接填字段键的话，用户看到的是「缺少必填列：task_id、name」——
     * 他手上的模板里根本没有这两列名，只看到「编号」「名称」，不知道该补什么。
     * 别名表的第一个就是模板里的写法，拿它当文案。
     *
     * @param field 字段名（如 task_id）
     * @return 中文叫法；无别名时原样返回字段名
     */
    public static String displayLabel(String field) {
        List<String> aliases = ALIASES.get(field);
        return aliases == null || aliases.isEmpty() ? field : aliases.get(0);
    }

    private static Map<String, List<String>> buildAliases() {
        Map<String, List<String>> aliases = new LinkedHashMap<>();
        aliases.put("task_id", List.of("编号", "任务编号", "task_id", "taskid"));
        aliases.put("name", List.of("名称", "任务名称", "name"));
        aliases.put("wbs_code", List.of("WBS", "WBS编码", "wbs_code", "wbscode"));
        aliases.put("parent_task_id", List.of("父任务编号", "上级编号", "父编号", "parent_task_id"));
        aliases.put("plan_start", List.of("计划开始", "开始时间", "开始", "plan_start", "planstart"));
        aliases.put("plan_finish", List.of("计划结束", "结束时间", "结束", "plan_finish", "planfinish"));
        aliases.put("duration_minutes", List.of("工期", "工期(分钟)", "duration_minutes",
            "durationminutes"));
        aliases.put("progress", List.of("进度", "进度(%)", "progress"));
        aliases.put("is_milestone", List.of("是否里程碑", "里程碑", "is_milestone"));
        aliases.put("time_locked", List.of("锁定时间", "时间锁定", "time_locked"));
        return Map.copyOf(aliases);
    }
}
