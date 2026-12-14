package com.bank.cutplan.schedule.domain.repository;

import com.bank.cutplan.task.domain.model.Task;
import java.util.List;

/**
 * 基线快照序列化端口（T-S4-06）。
 *
 * <p>应用层不引 Jackson：应用层只管「快照要含哪些字段」，JSON 怎么写是序列化细节，
 * 放在基础设施层换实现（换格式、加压缩）时不必动应用层。
 *
 * <p>端口放在领域层而不是应用层：架构规则要求依赖只能指向内层，
 * 基础设施实现应用层定义的接口等于让基础设施依赖外层，方向反了。
 */
public interface BaselineSnapshotWriter {

    /** 把任务列表写成快照 JSON。 */
    String write(List<Task> tasks);
}
