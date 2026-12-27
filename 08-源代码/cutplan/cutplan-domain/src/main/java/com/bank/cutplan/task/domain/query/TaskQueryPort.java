package com.bank.cutplan.task.domain.query;

import com.bank.cutplan.task.domain.model.Task;
import java.util.List;

/**
 * 任务列表的筛选/排序/分页取数端口（需求 V2.0 · 4.17.1~4.17.3）。
 *
 * <p>为什么另开一个端口而不是往 {@code TaskRepository} 上加方法：
 * 领域仓储的注释写明「不提供按任意条件查」——筛选是查询侧的需求，
 * 把它塞回领域仓储会让排程/重算那些真正依赖领域语义的调用方也看得见它。
 *
 * <p>总数与当前页必须分成两个方法：分组的筛选基数是「全部任务」而不是当前页，
 * 把两者合并成一次返回（例如把 count 塞进页对象里）迟早会有人拿页内条数当总数。
 */
public interface TaskQueryPort {

    /**
     * 按条件取一页任务（不分页时返回整计划，顺序同旧行为）。
     *
     * @param planId 计划主键
     * @param query  筛选/排序/分页条件
     * @return 当前页任务，按条件排序
     */
    List<Task> findPage(long planId, TaskQueryCriteria query);

    /**
     * 满足同一筛选条件的任务总数（与分页无关）。
     *
     * @param planId 计划主键
     * @param query  只取其中的 filters，排序/分页忽略
     * @return 总数
     */
    int countPage(long planId, TaskQueryCriteria query);
}
