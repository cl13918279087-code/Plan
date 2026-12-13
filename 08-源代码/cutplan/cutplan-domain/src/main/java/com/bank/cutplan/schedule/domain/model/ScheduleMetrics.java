package com.bank.cutplan.schedule.domain.model;

/**
 * 一次重算的四段耗时（T-S2-12，设计 §2.7 与 §5.4.8）。
 *
 * <p>为什么必须分段打点：用户只会说「这次重算花了 5 秒」，不会说「慢在哪儿」。
 * 没有分段耗时，排查就只能靠加临时日志反复重跑，而复现一次长耗时现场往往要等到
 * 下一次投产窗口。四段数字齐了，责任段一眼就定位到。
 *
 * <p>四段的含义：
 * <ul>
 *   <li>{@code closureMs} —— 位图 BFS 求下游闭包</li>
 *   <li>{@code topoMs} —— 取拓扑序（命中缓存时接近 0）</li>
 *   <li>{@code forwardMs} —— 按拓扑序正推（含日历计算）</li>
 *   <li>{@code serializeMs} —— 把变更组装成预览并写入令牌存储</li>
 * </ul>
 *
 * @param closureMs   闭包计算耗时（毫秒）
 * @param topoMs      拓扑序耗时（毫秒）
 * @param forwardMs   正推耗时（毫秒）
 * @param serializeMs 变更序列化与写入耗时（毫秒）
 * @param totalMs     整次重算的墙钟耗时（毫秒），含加载与落库之外的编排开销
 */
public record ScheduleMetrics(
    long closureMs,
    long topoMs,
    long forwardMs,
    long serializeMs,
    long totalMs
) {

    /** 尚未采集任何分段时的空值。 */
    public static ScheduleMetrics empty() {
        return new ScheduleMetrics(0, 0, 0, 0, 0);
    }

    /**
     * 机器可解析的一行摘要。
     *
     * <p>用 {@code key=value} 而不是中文句子：日志采集侧要按字段切分出直方图，
     * 一句话是切不开的。
     */
    public String describe() {
        return "closureMs=" + closureMs
            + " topoMs=" + topoMs
            + " forwardMs=" + forwardMs
            + " serializeMs=" + serializeMs
            + " totalMs=" + totalMs;
    }
}
