package com.bank.cutplan.io.domain.repository;

/**
 * 计划导出端口（T-S4-03）。
 *
 * <p>放在 domain 而不是直接用 POI：渲染器是基础设施的事，
 * 用例层不该看见 SXSSF、样式、公式这些细节（ArchUnit L2 也不允许 application
 * 依赖 infrastructure）。
 *
 * <p>实现方负责把「计划里的任务」变成「模板里的行」，
 * 用例层只关心「导出完了没有、文件在哪」。
 */
public interface PlanExporter {

    /**
     * 导出计划。
     *
     * @param planId     计划
     * @param templateId 模板；null 表示系统默认模板
     * @return 导出结果
     */
    ExportResult export(long planId, Long templateId);

    /**
     * 导出结果。
     *
     * @param fileToken 文件令牌
     * @param totalRows 导出行数
     */
    record ExportResult(String fileToken, int totalRows) {
    }
}
