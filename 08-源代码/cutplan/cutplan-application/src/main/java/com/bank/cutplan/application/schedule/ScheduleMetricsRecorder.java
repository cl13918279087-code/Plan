package com.bank.cutplan.application.schedule;

import com.bank.cutplan.schedule.domain.model.ScheduleMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 排程四段耗时记录器（T-S2-12）。
 *
 * <p>打一行机器可解析的日志（{@code key=value}），并把指标随业务结果带回，
 * 让「这次为什么慢」有据可查：
 * <ul>
 *   <li>日志 —— 排查长耗时现场的唯一手段（设计 §2.7）</li>
 *   <li>返回体 —— 联调时前端与压测脚本能直接读到各段数字</li>
 * </ul>
 *
 * <p>为什么不用 Micrometer：项目还没接 actuator，注册表没有导出端，
 * 计时器收集上来也无人可读；等 S5（压测上线）接入观测栈时再把这段换成
 * {@code MeterRegistry} 计时器，届时只需替换本类。
 */
public class ScheduleMetricsRecorder {

    private static final Logger log = LoggerFactory.getLogger(ScheduleMetricsRecorder.class);

    /**
     * 记录一次重算的四段耗时。
     *
     * @param planId       计划主键
     * @param metrics      四段耗时
     * @param closureSize  闭包内节点数
     * @param changedTasks 产生变更的任务数
     */
    public void record(Long planId, ScheduleMetrics metrics, int closureSize, int changedTasks) {
        log.info("排程四段耗时 planId={} {} closureSize={} changedTasks={}",
            planId, metrics.describe(), closureSize, changedTasks);
    }
}
