package com.bank.cutplan.adapter.web.ws;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 协同事件信封（设计 §7.4）。
 *
 * <p>{@code seq} 是**每计划一条**单调递增的序号，不是全局序号：前端只关心
 * 「同一计划的事件有没有漏」，跨计划比大小没有意义。用全局序号会让两个计划的
 * 序号互相拉扯，补发时判断「有没有断档」还得先按计划过滤，白绕一圈。
 *
 * @param type    事件类型，取值见设计 §7.4 表格
 * @param planId  所属计划
 * @param seq     计划内序号，从 1 起
 * @param payload 事件载荷；没有额外信息时为空 Map（不写 null，前端少一个判空分支）
 * @param ts      事件发生时刻
 */
public record PlanEvent(String type, long planId, long seq, Map<String, Object> payload, String ts) {

    /** 事件类型常量：字符串散落在各处最容易写错，统一收在这里。 */
    public static final String TASK_UPDATED = "TASK_UPDATED";
    public static final String TASK_STRUCTURE_CHANGED = "TASK_STRUCTURE_CHANGED";
    public static final String TASKS_BULK_UPDATED = "TASKS_BULK_UPDATED";
    public static final String LOCK_ACQUIRED = "LOCK_ACQUIRED";
    public static final String LOCK_RELEASED = "LOCK_RELEASED";
    public static final String CHANGE_SET_APPLIED = "CHANGE_SET_APPLIED";
    public static final String BASELINE_PUBLISHED = "BASELINE_PUBLISHED";
    /** 服务端补不齐断档时下发的指令：前端收到就整页重拉。 */
    public static final String RESYNC = "RESYNC";

    public PlanEvent {
        payload = payload == null ? Map.of() : Map.copyOf(payload);
    }

    /** 建事件；{@code seq} 由总线分配，这里只保证参数顺序不写反。 */
    public static PlanEvent of(String type, long planId, long seq, Map<String, Object> payload,
                               Instant at) {
        return new PlanEvent(type, planId, seq, payload, at.toString());
    }

    /** 便捷构造：载荷按 key/value 交替给出。 */
    public static Map<String, Object> payload(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }

    /** 转成线上报文（字段顺序固定，便于抓包比对与测试断言）。 */
    public Map<String, Object> toWire() {
        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("type", type);
        wire.put("planId", planId);
        wire.put("seq", seq);
        wire.put("payload", payload);
        wire.put("ts", ts);
        return wire;
    }

    /** 补发用：从事件列表里筛出序号大于 {@code lastSeq} 的部分。 */
    public static List<PlanEvent> after(List<PlanEvent> events, long lastSeq) {
        return events.stream().filter(event -> event.seq() > lastSeq).toList();
    }
}
