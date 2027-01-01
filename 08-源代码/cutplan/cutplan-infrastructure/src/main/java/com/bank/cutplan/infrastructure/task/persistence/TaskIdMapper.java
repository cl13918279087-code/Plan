package com.bank.cutplan.infrastructure.task.persistence;

import com.bank.cutplan.task.domain.repository.TaskIdSequenceRepository;
import com.bank.cutplan.task.domain.repository.TaskIdVoidRepository;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 编号序列与作废表的映射。
 *
 * <p>{@code nextval} 不能写在注解里用 {@code SELECT}：PostgreSQL 的序列不是事务资源，
 * 取号即使事务回滚也不回退（这正是我们要的：宁可跳号，不可重号）。
 *
 * <p><b>为什么每个查询都要 {@code useCache = false}：</b>MyBatis 默认开启会话级一级缓存，
 * 参数相同的 {@code SELECT} 第二次直接返回缓存结果——同一事务里连取两个号会拿到**同一个号**，
 * 后果是重号（比跳号严重得多）。{@code countVoid} 同理：作废登记完再查一次会读到缓存里的 0，
 * 于是「已作废」判断失效。只有显式关掉缓存才与真实库一致。
 */
@Mapper
public interface TaskIdMapper {

    @Select("SELECT nextval('task_id_seq_global')")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    long nextValue();

    @Select("SELECT last_value FROM task_id_seq_global")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    long currentValue();

    /** 仅测试用：把序列推到指定值，便于构造边界场景。 */
    @Select("SELECT setval('task_id_seq_global', #{value}, true)")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    long resetTo(@Param("value") long value);

    /**
     * 手工指定编号的取号段串行化锁（S-101）。
     *
     * <p>用事务级 advisory lock：随事务提交/回滚自动释放，不会因业务异常
     * 漏解锁；与序列表行锁无死锁风险（加锁顺序：本锁 → 序列表/作废表）。
     */
    @Select("SELECT 1 FROM pg_advisory_xact_lock(hashtext('cutplan_task_id_seq_global'))")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int lockAssign();

    /** 只前进不后退地把序列推到至少指定值（批量导入沿用外部编号后用）。 */
    @Select("SELECT setval('task_id_seq_global',"
        + " GREATEST((SELECT last_value FROM task_id_seq_global), #{value}), true)")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    long advanceTo(@Param("value") long value);

    @Select("SELECT count(1) FROM task_id_void WHERE scope_key = #{scopeKey} AND task_id = #{taskId}")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int countVoid(@Param("scopeKey") String scopeKey, @Param("taskId") String taskId);

    @Insert("INSERT INTO task_id_void (scope_key, task_id, reason, operator_id)"
        + " VALUES (#{scopeKey}, #{taskId}, #{reason}, #{operatorId})"
        + " ON CONFLICT (scope_key, task_id) DO NOTHING")
    int insertVoid(@Param("scopeKey") String scopeKey, @Param("taskId") String taskId,
                   @Param("reason") String reason, @Param("operatorId") Long operatorId);

    /** 序列端口实现。 */
    final class SequenceRepo implements TaskIdSequenceRepository {
        private final TaskIdMapper mapper;

        public SequenceRepo(TaskIdMapper mapper) {
            this.mapper = mapper;
        }

        @Override
        public long nextValue() {
            return mapper.nextValue();
        }

        @Override
        public long currentValue() {
            return mapper.currentValue();
        }

        @Override
        public void resetTo(long value) {
            mapper.resetTo(value);
        }

        @Override
        public void lockAssign() {
            mapper.lockAssign();
        }

        @Override
        public void advanceTo(long value) {
            mapper.advanceTo(value);
        }
    }

    /** 作废表端口实现。 */
    final class VoidRepo implements TaskIdVoidRepository {
        /** 一期编号全局唯一，不按计划重置（DD-1）。 */
        private static final String SCOPE = "GLOBAL";

        private final TaskIdMapper mapper;

        public VoidRepo(TaskIdMapper mapper) {
            this.mapper = mapper;
        }

        @Override
        public boolean exists(String taskId) {
            return mapper.countVoid(SCOPE, taskId) > 0;
        }

        @Override
        public void insert(String taskId, Long planId, Long operatorId, String reason) {
            mapper.insertVoid(SCOPE, taskId, reason == null ? "MANUAL_SKIP" : reason, operatorId);
        }
    }
}
