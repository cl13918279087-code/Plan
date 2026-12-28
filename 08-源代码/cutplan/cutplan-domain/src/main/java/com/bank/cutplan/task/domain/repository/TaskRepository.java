package com.bank.cutplan.task.domain.repository;

import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.WbsCode;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 任务仓储端口（domain 侧定义，infrastructure 实现）。
 *
 * <p>刻意只暴露领域需要的查询，不提供「按任意条件查」——
 * 一旦开了通用条件查询，业务逻辑会慢慢从领域对象漏到 SQL 里。
 */
public interface TaskRepository {

    Optional<Task> findById(Long taskPk);

    Optional<Task> findByTaskId(String taskId);

    /** 编号是否已被在册任务占用（取号与手工指定时校验）。 */
    boolean existsByTaskId(String taskId);

    /** 某父下的直接子任务，按 sort_no 升序；parentId 为 null 表示顶级。 */
    List<Task> findByParent(Long planId, Long parentId);

    /** 整棵树（构建内存图排程用）。 */
    List<Task> findByPlan(Long planId);

    /**
     * 按主键批量取（重算应用时一次性把受影响的任务读出来做版本校验）。
     *
     * <p>批量而不是循环 findById：受影响任务可能上千个（5000 任务计划的级联），
     * 逐个查就是上千次往返，而版本校验必须在写之前一次性做完。
     *
     * @param taskPks 任务主键集合；空集合直接返回空列表
     */
    List<Task> findByIds(Collection<Long> taskPks);

    /**
     * 取时间视窗内的任务（A-14 甘特视窗数据）。
     *
     * <p>甘特不用「一次性全量加载」：5000 任务全字段约 3MB JSON，首屏 2s 指标会破。
     * 做法是「视窗时间范围 + 分页」，横向滚动时按新视窗重新取数，
     * 已加载的保持在前端 Map 中不重复请求。
     *
     * <p>裁剪条件是「与视窗有交集」：{@code plan_finish >= viewStart 且 plan_start <= viewEnd}。
     * 用「完全落在视窗内」会漏掉跨边界的任务——那正是用户最想看到的那条。
     *
     * @param limit  每页条数
     * @param offset 偏移量
     */
    List<Task> findByPlanWindow(Long planId, Instant windowStart, Instant windowEnd,
                                int limit, int offset);

    /** 时间视窗内的任务总数（分页用）。 */
    int countByPlanWindow(Long planId, Instant windowStart, Instant windowEnd);

    /**
     * 按主键批量取关键路径派生字段（S-05，需求 4.13.3）。
     *
     * <p>派生字段不落在 {@link Task} 领域模型上（S-03 刻意只走仓储旁路写），
     * 甘特要在同一页里按主键一次取回，避免逐条查库。
     * 返回的行不回填 {@code is_critical} 默认值：未排期任务 total_float 为 null。
     *
     * @param taskPks 任务主键；空集合直接返回空表，不发 SQL
     */
    List<ScheduleDerived> findScheduleDerived(List<Long> taskPks);

    /**
     * 一条派生字段读数。
     *
     * @param taskPk             任务主键
     * @param critical           是否在关键路径上（TF=0）
     * @param totalFloatMinutes  总时差（工作日分钟）；null=尚未计算，负值=不可行
     */
    record ScheduleDerived(Long taskPk, boolean critical, Integer totalFloatMinutes) {
    }

    /**
     * 批量写回重算结果（T-S2-10，UNNEST 一次提交）。
     *
     * <p>只写 {@code plan_start} / {@code plan_finish} / {@code duration_minutes}
     * 三列并自增版本；名称、责任人这些不碰——重算不该覆盖别人改的东西。
     *
     * <p>每行都带乐观锁条件（{@code WHERE id = ? AND version = ?}）：
     * 只要有一行在预览之后被人动过，这行就更新不到，整批的返回行数会少于入参条数，
     * 由调用方判定为版本漂移并回滚。
     *
     * @param updates    待写回的行；按 taskPk 升序传入（统一加锁顺序，见设计 §8.7）
     * @param operatorId 操作人
     * @return 实际更新的行数；小于入参条数即表示有行发生版本漂移
     */
    int updateScheduleBatch(List<ScheduleUpdate> updates, long operatorId);

    /**
     * 批量写回关键路径派生字段（S-03，需求 4.13.2）。
     *
     * <p>只写 {@code is_critical} / {@code total_float_minutes}，**不递增 version**：
     * 派生字段是系统推算结果，不是用户意图，递增会让前端在重算预览之后凭空撞版本冲突。
     *
     * <p>传入的必须是全计划每个任务的一行（未排期任务 critical=false、float=null）：
     * 整行覆盖才能把「上一轮是关键、这一轮不再是」的旧标记清掉，只更新 true 的行会残留假关键。
     */
    int updateDerivedBatch(List<DerivedUpdate> updates, long operatorId);

    /**
     * 归一后的来源落库（S-13e2b2，需求 4.26 决策②-1）：只对传入的行把
     * {@code time_source} 退回 SCHEDULED、清 {@code time_source_by/at}，并把 MSO 约束清成 ASAP。
     *
     * <p>只写来源与约束两事，**不递增 version**（version 已由同一次应用的
     * {@link #updateScheduleBatch} 推过一格）。
     *
     * <p>只传被归一的种子主键：同批次其他行（含同一次重算里的人工种子）来源一概不碰。
     *
     * @param taskPks    待归一的任务主键；空表直接返回 0
     * @param operatorId 操作人
     * @return 实际更新的行数
     */
    default int normalizeTimeSource(List<Long> taskPks, long operatorId) {
        throw new UnsupportedOperationException("normalizeTimeSource 未实现");
    }

    /**
     * 一条派生字段写回：临界标记 + 总时差（工作日分钟，null 表示尚未计算/不可计算）。
     *
     * @param taskPk             任务主键
     * @param critical           是否在关键路径上（TF=0）
     * @param totalFloatMinutes  总时差（分钟）；负值表示不可行；未排期任务为 null
     */
    record DerivedUpdate(Long taskPk, boolean critical, Integer totalFloatMinutes) {
        public DerivedUpdate {
            if (taskPk == null) {
                throw new IllegalArgumentException("taskPk 不能为空");
            }
        }
    }

    /** 子树查询：wbs_code 以 prefix 开头的全部任务（物化路径，一次扫描）。 */
    List<Task> findSubtree(Long planId, String prefix);

    /** 新建返回主键；更新按主键写回并校验 version。 */
    Long save(Task task);

    /** 分片批量写，单片上限 500（避免长事务与参数上限）。 */
    void saveAll(List<Task> tasks);

    /** 批量改 WBS 位置，不递增 version。 */
    void updateWbsBatch(List<WbsUpdate> updates);

    /**
     * 子树前缀重写：一条 SQL 完成，不做 N 次查询。
     *
     * @return 实际改写的行数（供接口回传「影响 N 个节点」）
     */
    int rewriteSubtreePrefix(Long planId, String oldPrefix, String newPrefix, Long excludePk);

    /** 同步汇总标记。 */
    void markSummary(Long taskPk, boolean summary);

    /**
     * 软删整棵子树（含自身）。一条 SQL 完成。
     *
     * <p>为什么不做 N 次 {@code save}：1000 节点的子树就是 1000 次往返 + 1000 次乐观锁校验，
     * 而删除是单方面的意图，不与其他人的修改协商——它是「整棵树一起消失」，中途失败没有意义。
     *
     * @param wbsPrefix 自身 {@code WbsCode.value()}（不带结尾点）；内部按 {@code 值} 或 {@code 值.} 前缀匹配，
     *                  不会误伤 {@code 1.2} vs {@code 1.20}
     * @return 实际删除的行数
     */
    int markDeletedSubtree(Long planId, String wbsPrefix);

    /** 同级子任务数量（校验目标位置合法用）。 */
    int countChildren(Long planId, Long parentId);

    /**
     * 批量判断哪些父节点还有子任务（树懒加载算 {@code hasChildren} 用）。
     *
     * <p>为什么不在循环里逐个 {@code countChildren}：一层 200 个节点就是 200 次往返，
     * 正好坐在首屏关键路径上。一次 IN 查询拿到全部「有孩子」的父主键，
     * 调用方再本地判存在性。
     *
     * @param parentPks 待判断的父主键集合
     * @return 其中确实有在册子任务的主键（不含 null）
     */
    java.util.Set<Long> findParentIdsWithChildren(Long planId);

    /** 该任务的最新 WBS，用于判断前缀是否需要重写。 */
    Optional<WbsCode> findWbsCode(Long taskPk);
}