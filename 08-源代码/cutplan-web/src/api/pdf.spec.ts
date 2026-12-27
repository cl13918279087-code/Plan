import { describe, expect, it } from 'vitest'
import { http, ApiError } from '@/api/client'
import { downloadPlanPdf } from '@/api/pdf'

/**
 * PDF 导出接口封装（4.21.3，S-24c）。
 *
 * <p>这层唯一的真风险：失败时后端回的是 JSON 包装体，但 `responseType=blob`
 * 让它变成 Blob，全局拦截器读不到 code 会一律降级成 E10005——那样界面的
 * 「计划不存在/没有已排期任务」分派永远命中不了，用户只看到「服务异常」。
 * 所以这里必须钉住「错误码能从 Blob 里解回来」。
 */

type Adapter = (config: { url?: string; method?: string }) => {
  status: number
  data: unknown
  headers?: Record<string, string>
}

function stub(handler: Adapter): Array<{ url?: string; method?: string }> {
  const calls: Array<{ url?: string; method?: string }> = []
  http.defaults.adapter = async (config: any) => {
    calls.push({ url: config.url, method: config.method })
    const result = handler(config)
    return {
      data: result.data,
      status: result.status,
      statusText: 'OK',
      headers: result.headers ?? {},
      config,
    }
  }
  return calls
}

const jsonBlob = (body: unknown) =>
  new Blob([JSON.stringify(body)], { type: 'application/json' })

describe('downloadPlanPdf', () => {
  it('成功时拿回字节与 Content-Disposition 里的文件名', async () => {
    const calls = stub(() => ({
      status: 200,
      data: new Blob(['%PDF-1.4 fake'], { type: 'application/pdf' }),
      headers: {
        'content-type': 'application/pdf',
        'content-disposition': 'attachment; filename="gantt-1024-20261228-040000.pdf"',
      },
    }))

    const file = await downloadPlanPdf(1024)

    expect(calls[0].url).toBe('/plans/1024/export/pdf')
    expect(calls[0].method).toBe('get')
    expect(file.fileName).toBe('gantt-1024-20261228-040000.pdf')
    expect(file.blob.size).toBeGreaterThan(0)
  })

  it('没有 Content-Disposition 时退到默认文件名 gantt-<planId>.pdf', async () => {
    stub(() => ({
      status: 200,
      data: new Blob(['%PDF'], { type: 'application/pdf' }),
      headers: { 'content-type': 'application/pdf' },
    }))

    const file = await downloadPlanPdf(7)

    expect(file.fileName).toBe('gantt-7.pdf')
  })

  it('E20002 从 JSON 错误体里解出真实错误码，不降级成 E10005', async () => {
    stub(() => ({
      status: 404,
      data: jsonBlob({ code: 'E20002', message: '计划不存在', traceId: 't-1', data: null }),
      headers: { 'content-type': 'application/json' },
    }))

    await expect(downloadPlanPdf(99)).rejects.toMatchObject({
      code: 'E20002',
      message: '计划不存在',
      httpStatus: 404,
    })
  })

  it('E10001（计划没有已排期任务）的文案原样透传给界面', async () => {
    stub(() => ({
      status: 400,
      data: jsonBlob({
        code: 'E10001',
        message: '计划没有已排期的任务，无法导出 PDF',
        traceId: 't-2',
        data: null,
      }),
      headers: { 'content-type': 'application/json' },
    }))

    try {
      await downloadPlanPdf(5)
      expect.unreachable('应该抛错')
    } catch (e) {
      expect(e).toBeInstanceOf(ApiError)
      expect((e as ApiError).code).toBe('E10001')
      expect((e as Error).message).toBe('计划没有已排期的任务，无法导出 PDF')
    }
  })

  it('错误体不是 JSON（网关 HTML 页）时回 E10005 而不是抛解析异常', async () => {
    stub(() => ({
      status: 502,
      data: new Blob(['<html>Bad Gateway</html>'], { type: 'text/html' }),
      headers: { 'content-type': 'text/html' },
    }))

    await expect(downloadPlanPdf(5)).rejects.toMatchObject({ code: 'E10005' })
  })

  it('200 但响应被包成 JSON（网关改写）不当作 PDF 交付', async () => {
    stub(() => ({
      status: 200,
      data: jsonBlob({ code: 'E10005', message: '服务异常', traceId: 't-3', data: null }),
      headers: { 'content-type': 'application/json' },
    }))

    await expect(downloadPlanPdf(5)).rejects.toMatchObject({ code: 'E10005' })
  })

  it('网络层无响应（超时/断网）回 E10005 且 httpStatus 为 0', async () => {
    http.defaults.adapter = async () => {
      throw new Error('timeout of 60000ms exceeded')
    }

    await expect(downloadPlanPdf(5)).rejects.toMatchObject({
      code: 'E10005',
      httpStatus: 0,
    })
  })
})
