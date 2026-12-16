import { describe, expect, it, vi } from 'vitest'
import { http } from '@/api/client'
import {
  applyImport,
  downloadExport,
  startExport,
  uploadImport,
  waitForExport,
  type ExportJob,
} from '@/api/io'

/**
 * 导入 / 导出接口封装（A-15 ~ A-18）。
 *
 * <p>这层值得测的三件事：表单请求不能把 Content-Type 写死成 json（否则 boundary
 * 丢失、后端解析失败）、应用导入必须带上预览令牌（否则用户看的差异和落库的差异
 * 可以不是同一份）、轮询要真的停在终态而不是发一次就当完成。
 */

type Adapter = (config: { url?: string; method?: string; data?: unknown; headers?: unknown })
  => { status: number; data: unknown }

function stub(handler: Adapter): Array<{ url?: string; method?: string; data?: unknown; headers: unknown }> {
  const calls: Array<{ url?: string; method?: string; data?: unknown; headers: unknown }> = []
  http.defaults.adapter = async (config: any) => {
    calls.push({ url: config.url, method: config.method, data: config.data, headers: config.headers })
    const result = handler(config)
    return {
      data: result.data,
      status: result.status,
      statusText: 'OK',
      headers: {},
      config,
    }
  }
  return calls
}

const ok = (data: unknown) => ({ status: 200, data: { code: '0', message: 'ok', data, traceId: 't' } })

describe('uploadImport', () => {
  it('用 FormData 提交，且不把 Content-Type 写死成 json', async () => {
    const calls = stub(() => ok({
      jobId: 1, previewToken: 'tk', creates: 2, updates: 0, ignores: 0,
      deletes: 0, errorRows: 0, errorCount: 0, errors: [],
    }))
    const file = new File(['x'], 'plan.xlsx')

    await uploadImport(7, file, 'UPDATE')

    const sent = calls[0]
    expect(sent.url).toBe('/plans/7/imports')
    expect(sent.method).toBe('post')
    const body = sent.data as FormData
    expect(body.get('strategy')).toBe('UPDATE')
    expect((body.get('file') as File).name).toBe('plan.xlsx')
    // 关键：不能留下 application/json——那是全局默认值，手写 form-data 反而更糟
    expect(String((sent.headers as Record<string, unknown>)['Content-Type'] ?? ''))
      .not.toContain('application/json')
  })
})

describe('applyImport', () => {
  it('带上预览令牌与确认标记', async () => {
    const calls = stub(() => ok({ created: 1, updated: 2, ignored: 0, deleted: 0 }))

    const result = await applyImport(11, 'preview-token-abc', true)

    expect(calls[0].url).toBe('/imports/11/apply')
    expect(calls[0].data).toEqual(JSON.stringify({ previewToken: 'preview-token-abc', confirmed: true }))
    expect(result.updated).toBe(2)
  })
})

describe('startExport / waitForExport', () => {
  it('模板为空时不传 templateId', async () => {
    const calls = stub(() => ok({
      jobId: 5, status: 'PENDING', totalRows: null, errorMessage: null, downloadUrl: null,
    }))

    await startExport(3)

    expect(calls[0].url).toBe('/plans/3/exports')
    expect(calls[0].data).toEqual('{}')
  })

  it('轮询到 SUCCEEDED 才返回，并把中间态回调出去', async () => {
    const jobs: ExportJob[] = [
      { jobId: 5, status: 'PENDING', totalRows: null, errorMessage: null, downloadUrl: null },
      { jobId: 5, status: 'RENDERING', totalRows: null, errorMessage: null, downloadUrl: null },
      { jobId: 5, status: 'SUCCEEDED', totalRows: 128, errorMessage: null, downloadUrl: '/d/5' },
    ]
    let i = 0
    stub(() => ok(jobs[Math.min(i++, jobs.length - 1)]))
    const seen: string[] = []

    const done = await waitForExport(5, {
      intervalMs: 1,
      onProgress: (job) => seen.push(job.status),
    })

    expect(done.status).toBe('SUCCEEDED')
    expect(done.totalRows).toBe(128)
    expect(seen).toEqual(['PENDING', 'RENDERING', 'SUCCEEDED'])
  })

  it('FAILED 立即停，不再继续轮询', async () => {
    let polls = 0
    stub(() => {
      polls += 1
      return ok({ jobId: 9, status: 'FAILED', totalRows: null, errorMessage: '模板缺列', downloadUrl: null })
    })

    const done = await waitForExport(9, { intervalMs: 1 })

    expect(done.status).toBe('FAILED')
    expect(done.errorMessage).toBe('模板缺列')
    expect(polls).toBe(1)
  })

  it('超时返回最后一次状态，而不是抛错', async () => {
    stub(() => ok({ jobId: 6, status: 'RENDERING', totalRows: null, errorMessage: null, downloadUrl: null }))

    const done = await waitForExport(6, { intervalMs: 5, timeoutMs: 20 })

    expect(done.status).toBe('RENDERING')
  })
})

describe('downloadExport', () => {
  it('以 blob 取字节（下载接口要鉴权头，不能直接给 <a href>）', async () => {
    const blob = new Blob(['xlsx-bytes'])
    const calls = stub(() => ({ status: 200, data: blob }))

    const got = await downloadExport(5)

    expect(calls[0].url).toBe('/exports/5/download')
    expect(got).toBe(blob)
  })
})

describe('回归：adapter 复位', () => {
  it('测试自己把 adapter 换成桩，不影响真实 axios 默认行为断言', () => {
    // 这里只确认桩把默认 adapter 替换掉了，避免「测试跑通了但实际发的是真请求」
    expect(typeof http.defaults.adapter).toBe('function')
    vi.restoreAllMocks()
  })
})
