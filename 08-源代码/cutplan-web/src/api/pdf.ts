import { http, toApiError } from './client'

/**
 * 甘特图 PDF 导出（需求 4.21.3 / 切片 S-24b 后端、S-24c 前端）。
 *
 * <p>与 Excel 导出（A-15 异步任务）不同：PDF 是**同步**返回字节流，
 * 点一下就要么拿到 PDF，要么拿到错误码，没有 jobId 可轮询。
 *
 * <p>两处坑：
 * 1. 成功响应不是统一包装体（就是一串 PDF 字节），全局拦截器会原样放行；
 * 2. **失败响应是 JSON 包装体，但 responseType=blob 时它是个 Blob**——
 *    拦截器读不到 `code`，会把 E20002/E10001 一律降级成 E10005「服务异常」。
 *    所以这里用 `validateStatus: () => true` 自己接状态码，再把 Blob 解回
 *    JSON 拿真实错误码，否则界面的分派提示永远不会命中。
 */

/** 导出结果：字节 + 服务端给的文件名（Content-Disposition 里带时间戳）。 */
export interface PlanPdfFile {
  blob: Blob
  fileName: string
}

/** 从 `attachment; filename="gantt-1024-20261228-040000.pdf"` 里取文件名。 */
export function parsePdfFileName(disposition: unknown, planId: number): string {
  const raw = typeof disposition === 'string' ? disposition : ''
  const hit = /filename="?([^";]+)"?/i.exec(raw)
  const name = hit?.[1]?.trim()
  return name ? name : `gantt-${planId}.pdf`
}

/** Blob → 文本。优先 `Blob.text()`，缺失时退到 FileReader（老 jsdom / 老浏览器）。 */
async function readBlobText(blob: Blob): Promise<string> {
  if (typeof blob.text === 'function') {
    return blob.text()
  }
  return new Promise<string>((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(String(reader.result ?? ''))
    reader.onerror = () => reject(reader.error)
    reader.readAsText(blob)
  })
}

/** 把 JSON 错误体 blob 解成真实错误码；解不出来时按通用服务异常处理。 */
async function blobError(status: number, blob: Blob): Promise<Error> {
  let text = ''
  try {
    text = await readBlobText(blob)
  } catch {
    text = ''
  }
  try {
    const envelope = JSON.parse(text) as {
      code?: string
      message?: string
      traceId?: string
      data?: unknown
    }
    if (envelope && typeof envelope.code === 'string' && envelope.code !== '0') {
      return toApiError(envelope.code, envelope.message ?? '导出失败',
        status, envelope.traceId ?? '', envelope.data)
    }
  } catch {
    // 不是 JSON：服务端/网关回了 HTML 错误页，只能给通用提示
  }
  return toApiError('E10005', '服务异常', status, '', undefined)
}

/** 4.21.3：下载甘特图 PDF。失败抛 {@code ApiError}（code 为后端真实错误码）。 */
export async function downloadPlanPdf(planId: number): Promise<PlanPdfFile> {
  let response
  try {
    response = await http.get(`/plans/${planId}/export/pdf`, {
      responseType: 'blob',
      // 同步渲染，任务多时要等一会儿：比默认的 15s 宽一些
      timeout: 60_000,
      // 自己接住非 2xx，才能把 JSON 错误体解回来（见文件头注释第 2 条）
      validateStatus: () => true,
    })
  } catch (e) {
    // 没有响应（断网/超时）：与全局拦截器同一口径
    throw toApiError('E10005', e instanceof Error ? e.message : '网络异常', 0, '', undefined)
  }

  const contentType = String(response.headers?.['content-type'] ?? '')
  const data = response.data as unknown
  const isBlob = typeof Blob !== 'undefined' && data instanceof Blob

  if (response.status >= 200 && response.status < 300 && !contentType.includes('json')) {
    return {
      blob: isBlob ? (data as Blob) : new Blob([data as BlobPart], { type: 'application/pdf' }),
      fileName: parsePdfFileName(response.headers?.['content-disposition'], planId),
    }
  }
  // 错误：网关/后端给了 JSON（Blob 或对象两种形态都要能解）
  if (isBlob) {
    throw await blobError(response.status, data as Blob)
  }
  if (data && typeof data === 'object' && 'code' in (data as Record<string, unknown>)) {
    const envelope = data as { code: string; message?: string; traceId?: string; data?: unknown }
    throw toApiError(envelope.code, envelope.message ?? '导出失败',
      response.status, envelope.traceId ?? '', envelope.data)
  }
  throw toApiError('E10005', '服务异常', response.status, '', undefined)
}
