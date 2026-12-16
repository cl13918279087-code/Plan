import { http, request } from './client'

/**
 * 导入 / 导出接口封装（A-15 ~ A-18）。
 *
 * <p>这组接口和任务增删改不同：导入是「先看差异再落库」两步，导出是
 * 「先发起再轮询」异步任务，都不适合塞进 task.ts。
 */

/** 导入覆盖策略。后端三选一且没有默认值（默认覆盖会毁数据，默认不覆盖又常被用错）。 */
export type ImportStrategy = 'SKIP' | 'UPDATE' | 'REPLACE'

/** 一行的解析错误，精确到「第几行第几列」——业务方拿「导入有错」没法处理。 */
export interface ImportRowError {
  row: number
  column: string
  message: string
}

/** A-17 上传并解析的返回：差异统计 + 预览令牌 + 行错误明细。 */
export interface ImportPreview {
  jobId: number
  previewToken: string
  creates: number
  updates: number
  ignores: number
  deletes: number
  errorRows: number
  errorCount: number
  errors: ImportRowError[]
}

/** A-18 应用导入的结果。 */
export interface ImportApplyResult {
  created: number
  updated: number
  ignored: number
  deleted: number
}

/** 导出任务状态：PENDING → RENDERING → SUCCEEDED / FAILED。 */
export type ExportStatus = 'PENDING' | 'RENDERING' | 'SUCCEEDED' | 'FAILED'

/** A-15 / A-16 的导出任务视图。 */
export interface ExportJob {
  jobId: number
  status: ExportStatus
  totalRows: number | null
  errorMessage: string | null
  downloadUrl: string | null
}

/** A-17：上传文件并解析，返回与库中现状的差异。 */
export function uploadImport(planId: number, file: File,
                             strategy: ImportStrategy): Promise<ImportPreview> {
  const form = new FormData()
  form.append('file', file, file.name)
  form.append('strategy', strategy)
  return request<ImportPreview>({
    url: `/plans/${planId}/imports`,
    method: 'POST',
    data: form,
    // 全局默认是 application/json。表单必须让浏览器自己写 boundary，
    // 手动写 multipart/form-data 会丢掉 boundary，后端直接解析失败。
    headers: { 'Content-Type': undefined },
  })
}

/**
 * A-18：应用导入。
 *
 * <p>凭 previewToken 取回用户确认过的那一份差异——两次预览之间别人改了计划，
 * 令牌就对不上，后端会拒绝，而不是把用户没看过的差异写进库。
 */
export function applyImport(jobId: number, previewToken: string,
                            confirmed: boolean): Promise<ImportApplyResult> {
  return request<ImportApplyResult>({
    url: `/imports/${jobId}/apply`,
    method: 'POST',
    data: { previewToken, confirmed },
  })
}

/** A-15：发起导出（templateId 为空则用默认模板）。 */
export function startExport(planId: number, templateId?: number | null): Promise<ExportJob> {
  return request<ExportJob>({
    url: `/plans/${planId}/exports`,
    method: 'POST',
    data: templateId ? { templateId } : {},
  })
}

/** A-16：查询导出进度。 */
export function getExport(jobId: number): Promise<ExportJob> {
  return request<ExportJob>({ url: `/exports/${jobId}`, method: 'GET' })
}

/**
 * 下载导出文件。
 *
 * <p>不能直接把 downloadUrl 塞给 <a href>：下载接口要 X-User-Id 鉴权，
 * 浏览器直接跳转带不上这个头，只会拿到 401。所以先取字节再本地存盘。
 */
export async function downloadExport(jobId: number): Promise<Blob> {
  const response = await http.get(`/exports/${jobId}/download`, { responseType: 'blob' })
  return response.data as Blob
}

/** 轮询直到导出结束（或超时）。导出是异步任务，界面不能只发一次请求就干等。 */
export async function waitForExport(jobId: number, options: {
  intervalMs?: number
  timeoutMs?: number
  onProgress?: (job: ExportJob) => void
} = {}): Promise<ExportJob> {
  const intervalMs = options.intervalMs ?? 800
  const timeoutMs = options.timeoutMs ?? 60_000
  const deadline = Date.now() + timeoutMs
  for (;;) {
    const job = await getExport(jobId)
    options.onProgress?.(job)
    if (job.status === 'SUCCEEDED' || job.status === 'FAILED') {
      return job
    }
    if (Date.now() > deadline) {
      return job
    }
    await new Promise((resolve) => setTimeout(resolve, intervalMs))
  }
}
