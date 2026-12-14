package com.bank.cutplan.patrol.domain.model;

/**
 * 巡检用的任务结构行（T-S4-08）。
 *
 * <p>只带校验需要的字段：巡检每天扫全库，把整条 {@code Task} 聚合（含时间、工期、
 * 执行人数组）一起读进来会把内存与网络带宽都浪费在根本不参与校验的字段上。
 *
 * @param planId   所属计划
 * @param taskPk   任务主键
 * @param taskId   业务编号（六位），报问题时要让业务方认得出是哪一条
 * @param parentPk 父任务主键；根节点为 null
 * @param wbsCode  库里的 WBS 编号
 * @param sortNo   库里的排序号
 * @param level    库里的层级
 */
public record PlanTaskStructure(long planId, Long taskPk, String taskId, Long parentPk,
                                String wbsCode, int sortNo, int level) {
}
