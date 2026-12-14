package com.bank.cutplan.io.domain.model;

/**
 * 导出请求消息（T-S4-03）。
 *
 * <p>出箱消息的正文：只带够 worker 干活的信息，不带任务数据本身——
 * 数据要去库里读，塞进消息等于把整张表复制一遍。
 *
 * @param jobId      导出任务 id
 * @param planId     计划 id
 * @param templateId 模板 id；null 表示系统默认模板
 */
public record ExportRequest(long jobId, long planId, Long templateId) {
}
