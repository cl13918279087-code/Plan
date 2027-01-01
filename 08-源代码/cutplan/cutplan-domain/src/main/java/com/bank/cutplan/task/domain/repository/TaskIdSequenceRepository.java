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

    /**
     * 手工指定编号的取号段串行化锁（事务级，事务结束自动释放）。
     *
     * <p>手工指定要把「本次号之前的空洞」逐个写进作废表，这个推移过程必须与
     * 另一笔手工指定互斥：否则 A（目标 100）会把 B（目标 50）本次正要发出的
     * 000050 当成空洞写成 {@code MANUAL_SKIP}，作废表与活任务自相矛盾。
     *
     * <p>实现须在「读序列当前值」之前上锁，并在持锁期间读 {@link #currentValue()}；
     * 默认空实现仅服务内存替身，生产实现（{@code TaskIdMapper.SequenceRepo}）
     * 用 {@code pg_advisory_xact_lock} 串行化——新增生产实现时必须覆写本方法。
     */
    default void lockAssign() {
        // 内存替身无并发
    }

    /**
     * 把序列至少推到 {@code value}（只前进不后退）。
     *
     * <p>批量导入会沿用文件里的编号：这些号由外部系统发放，没人走过本系统的序列。
     * 若不把序列补齐，「下一个自动号」就可能落在导入号上，插入时撞唯一约束。
     *
     * <p>为什么不走 {@code assignManual}：那是逐个号作废登记，导入上百行就会
     * 产生上万条作废记录；而这里跳过的是「从未发出去的号」，本就不需要登记作废。
     *
     * @param value 目标值
     */
    void advanceTo(long value);

    /** 测试用：把序列推到指定值。生产代码不得调用。 */
    void resetTo(long value);
}
