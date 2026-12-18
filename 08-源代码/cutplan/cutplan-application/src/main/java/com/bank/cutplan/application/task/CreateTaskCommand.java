package com.bank.cutplan.application.task;

import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.DurationUnit;
import java.time.Instant;
import java.util.List;

/**
 * 新建任务命令（A-02）。
 *
 * <p>字段全部可选的对象用包装类型，由应用层统一判空并转成领域默认值；
 * 领域模型不接受"半个对象"，所以转换只发生在这里一次。
 *
 * @param planId        目标计划主键
 * @param parentPk      父任务主键；null 表示建为顶级任务
 * @param name          任务名称，必填
 * @param stageId       投产阶段；可空
 * @param systemId      所属系统；可空
 * @param durationValue 工期数值；里程碑传 0 或 null
 * @param durationUnit  工期单位；缺省按分钟
 * @param ownerId       责任人；可空
 * @param executorIds   执行人；null 视为空列表
 * @param milestone     是否里程碑
 * @param manualTaskId  手工指定编号；空串表示走自动取号
 * @param planStart     计划开始；可空
 * @param planFinish    计划结束；可空
 * @param constraintType 排程约束；缺省 ASAP
 * @param constraintDate 约束时间；ASAP 必须为 null
 */
public record CreateTaskCommand(
    Long planId,
    Long parentPk,
    String name,
    Long stageId,
    Long systemId,
    Integer durationValue,
    DurationUnit durationUnit,
    Long ownerId,
    List<Long> executorIds,
    boolean milestone,
    String manualTaskId,
    Instant planStart,
    Instant planFinish,
    ConstraintType constraintType,
    Instant constraintDate
) {

    public CreateTaskCommand {
        executorIds = executorIds == null ? List.of() : List.copyOf(executorIds);
    }
}
