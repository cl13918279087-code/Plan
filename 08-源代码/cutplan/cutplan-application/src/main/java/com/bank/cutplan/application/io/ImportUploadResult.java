package com.bank.cutplan.application.io;

import com.bank.cutplan.io.domain.model.ImportDiff;

/**
 * 上传并解析的结果（T-S4-04 / T-S4-05）。
 *
 * @param jobId      导入任务 id
 * @param diff       与库中现状的差异
 * @param previewToken 差异预览令牌；应用时凭它取回「用户确认过的那一份」
 * @param errorRows  解析出错的行数
 * @param errorCount 行错误条数（最多 200 条，可能被截断）
 */
public record ImportUploadResult(Long jobId, ImportDiff diff, String previewToken,
                                 int errorRows, int errorCount) {
}
