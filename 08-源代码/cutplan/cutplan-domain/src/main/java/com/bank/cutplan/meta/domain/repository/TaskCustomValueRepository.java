package com.bank.cutplan.meta.domain.repository;

import java.util.Map;

/**
 * 任务级自定义字段取值仓储（需求 4.19.3，S-18c2）。
 *
 * <p>取值整体存成 {@code task_custom_value.values} 的一个 JSON 对象，键为 {@code fieldKey}
 * （与 {@code meta_custom_field.field_key} 同一命名空间，4.19.2）。刻意不给「按列读写」：
 * 一次录入往往同时改多列，按列读会变成 N 次往返，而 GIN 索引本来就是给整行 JSON 建的。
 *
 * <p>没有 {@code delete}：删除字段定义只软删定义、值保留（4.19.4），
 * 任务删除由 {@code task} 的软删负责，本表不单独清理历史值。
 */
public interface TaskCustomValueRepository {

    /**
     * 读某任务的取值。
     *
     * @return 键为 {@code fieldKey} 的取值；从未录入过返回空表（不是 {@code null}）
     */
    Map<String, Object> findByTask(long taskPk);

    /**
     * 整行覆盖写入（不存在则插入）。
     *
     * <p>覆盖而不是按列 merge：调用方已经拿到「读-改-写」所需的完整快照，
     * 仓储层再做一次 merge 会和并发写互相盖掉对方的列。
     *
     * @param taskPk 任务主键
     * @param planId 所属计划（{@code task_custom_value.plan_id}，便于按计划取数）
     * @param values 完整取值对象；空表表示「全部清空」，仍写一行 {@code {}}
     */
    void save(long taskPk, long planId, Map<String, Object> values);
}