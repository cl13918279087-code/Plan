package com.bank.cutplan.schedule.domain.model;

import java.time.Instant;

/**
 * 基线快照里的一条任务（反序列化后的只读行，需求 V2.0 · 4.18.1）。
 *
 * <p>字段与 {@code JacksonBaselineSnapshotWriter} 写出的快照一一对应，
 * 但领域层不认识 JSON：反序列化由基础设施层的
 * {@code BaselineSnapshotReader} 实现负责。
 *
 * <p>{@code planStart}/{@code planFinish} 可空：发布基线时未排期的任务，
 * 快照里照实写 null（见写入器的口径），对比时归入不可比，不能当 0。
 *
 * @param taskPk          任务主键
 * @param wbsCode         WBS 编号
 * @param name            任务名
 * @param planStart       计划开始（可空）
 * @param planFinish      计划完成（可空）
 * @param durationMinutes 工期（分钟）
 */
public record BaselineSnapshotRow(Long taskPk, String wbsCode, String name, Instant planStart,
                                  Instant planFinish, int durationMinutes) {
}
