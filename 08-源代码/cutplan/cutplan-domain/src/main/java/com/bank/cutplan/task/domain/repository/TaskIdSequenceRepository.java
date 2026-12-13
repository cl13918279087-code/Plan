package com.bank.cutplan.task.domain.repository;

/**
 * 任务编号序列（DB 序列 {@code task_id_seq_global} 的端口）。
 *
 * <p>为什么必须走数据库序列而不是 Redis INCR：Redis 主从切换会回退计数，
 * 回退即重号；重号会让「一张表里两个同编号任务」这种事直接入库，
 * 事后只能靠人工判重。DB 序列在事务回滚时不回退，代价是产生空洞——
 * 空洞可解释，重号不可接受。
 */
public interface TaskIdSequenceRepository {

    /** 取下一个个值。单调递增，绝不回退。 */
    long nextValue();

    /** 当前已分配到的值（巡检与耗尽告警用）。 */
    long currentValue();

    /** 测试用：把序列推到指定值。生产代码不得调用。 */
    void resetTo(long value);
}
