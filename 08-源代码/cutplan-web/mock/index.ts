import type { Plugin } from 'vite'
import type { ServerResponse } from 'node:http'

/**
 * 本地 Mock（T-S3-01）。
 *
 * <p>后端没起来时前端也要能跑起来看效果——联调期后端经常在改，
 * 前端每改一处都要等后端重启，太慢。
 *
 * <p><b>只在 dev 生效</b>：Mock 是 vite 插件，生产构建里根本不存在这段代码。
 * 这一点必须守住，否则某个环境忘了配后端，页面却安安静静显示着一份假数据，
 * 等到投产窗口才发现。
 */

/** 统一的响应包装（设计 §7.1）。 */
function envelope(data: unknown, code = '0', message = 'ok'): string {
  return JSON.stringify({ code, message, data, traceId: 'mock-trace-id' })
}

interface MockTask {
  taskPk: number
  taskId: string
  planId: number
  parentPk: number | null
  wbsCode: string
  sortNo: number
  level: number
  isSummary: boolean
  name: string
  stageId: number | null
  systemId: number | null
  planStart: string | null
  planFinish: string | null
  durationMinutes: number
  calendarId: number | null
  isMilestone: boolean
  timeLocked: boolean
  constraintType: string
  constraintDate: string | null
  status: string
  progress: number
  ownerId: number | null
  executorIds: number[]
  version: number
}

/** 造一批示例任务：链式 + 一个汇总节点，覆盖树与甘特的两种形态。 */
function mockTasks(planId: number): MockTask[] {
  const count = Number(process.env.MOCK_TASK_COUNT ?? 12)
  const base = Date.parse('2026-12-20T01:00:00Z')
  const tasks: MockTask[] = []
  for (let i = 0; i < count; i++) {
    const start = new Date(base + i * 3600_000).toISOString()
    const finish = new Date(base + (i + 1) * 3600_000).toISOString()
    tasks.push({
      taskPk: 1000 + i,
      taskId: String(i + 1).padStart(6, '0'),
      planId,
      parentPk: null,
      wbsCode: String(i + 1),
      sortNo: i + 1,
      level: 1,
      isSummary: false,
      name: `示例任务 ${i + 1}`,
      stageId: null,
      systemId: null,
      planStart: start,
      planFinish: finish,
      durationMinutes: 60,
      calendarId: null,
      isMilestone: false,
      timeLocked: false,
      constraintType: 'ASAP',
      constraintDate: null,
      status: 'NOT_STARTED',
      progress: 0,
      ownerId: null,
      executorIds: [],
      version: 0,
    })
  }
  return tasks
}

/** 造一批示例依赖：相邻两两相连（形成一条链）。 */
function mockDependencies(tasks: MockTask[]): Array<{
  depId: number
  predecessorId: number
  successorId: number
  depType: string
  lagMinutes: number
}> {
  const deps: Array<{
    depId: number
    predecessorId: number
    successorId: number
    depType: string
    lagMinutes: number
  }> = []
  for (let i = 1; i < tasks.length; i++) {
    deps.push({
      depId: i,
      predecessorId: tasks[i - 1].taskPk,
      successorId: tasks[i].taskPk,
      depType: 'FS',
      lagMinutes: 0,
    })
  }
  return deps
}

function send(res: ServerResponse, status: number, body: string): void {
  res.statusCode = status
  res.setHeader('Content-Type', 'application/json; charset=utf-8')
  res.end(body)
}

/** 导出轮询计数器：让 Mock 能把 PENDING/RENDERING → SUCCEEDED 真的走过去。 */
let mockExportPolls = 0

/** 处理一条请求；返回 true 表示已处理。 */
function handle(res: ServerResponse, url: URL): boolean {
  const path = url.pathname.replace(/^\/api\/v1/, '')
  const planId = Number(path.match(/^\/plans\/(\d+)/)?.[1] ?? 1)

  if (path === '/plans') {
    // 与真后端一致：只返回「我参与的计划」的分页体，不返裸数组（D-13）
    send(res, 200, envelope({
      total: 1,
      items: [
        {
          id: 1,
          planCode: 'P-DEMO',
          planName: '示例投产计划',
          batchNo: 'B-2026-01',
          cutoverStart: '2026-12-20T00:00:00+08:00',
          cutoverFinish: '2026-12-22T00:00:00+08:00',
          calendarId: 1,
          status: 'DRAFT',
          planVersion: 1,
          role: 'EDITOR',
        },
      ],
    }))
    return true
  }
  // 导入 / 导出（A-15 ~ A-18）。Mock 只回固定结果：这里不解析 multipart，
  // 目的是让前端把「看差异 → 确认 → 应用」的交互跑通，不是在本地验解析逻辑。
  if (/^\/plans\/\d+\/imports$/.test(path)) {
    send(res, 200, envelope({
      jobId: 101,
      previewToken: 'mock-preview-token',
      creates: 3,
      updates: 1,
      ignores: 0,
      deletes: 0,
      errorRows: 1,
      errorCount: 1,
      errors: [{ row: 12, column: '工期', message: '不是数字' }],
    }))
    return true
  }
  if (/^\/imports\/\d+\/apply$/.test(path)) {
    send(res, 200, envelope({ created: 3, updated: 1, ignored: 0, deleted: 0 }))
    return true
  }
  if (/^\/plans\/\d+\/exports$/.test(path)) {
    mockExportPolls = 0
    send(res, 200, envelope({
      jobId: 202, status: 'PENDING', totalRows: null, errorMessage: null, downloadUrl: null,
    }))
    return true
  }
  if (/^\/exports\/\d+$/.test(path)) {
    // 第一次查还在渲染，第二次就成功——前端轮询代码在 Mock 下也能真实跑到两个态
    mockExportPolls += 1
    const done = mockExportPolls > 1
    send(res, 200, envelope({
      jobId: 202,
      status: done ? 'SUCCEEDED' : 'RENDERING',
      totalRows: done ? 128 : null,
      errorMessage: null,
      downloadUrl: done ? '/api/v1/exports/202/download' : null,
    }))
    return true
  }

  if (/^\/plans\/\d+\/tasks$/.test(path)) {
    send(res, 200, envelope(mockTasks(planId)))
    return true
  }
  if (/^\/plans\/\d+\/tasks\/tree$/.test(path)) {
    const parentPk = url.searchParams.get('parentPk')
    const tasks = mockTasks(planId)
      .filter((t) => (parentPk ? t.parentPk === Number(parentPk) : t.parentPk === null))
    send(res, 200, envelope(tasks))
    return true
  }
  if (/^\/plans\/\d+\/gantt$/.test(path)) {
    const tasks = mockTasks(planId)
    send(res, 200, envelope({
      planId,
      tasks,
      dependencies: mockDependencies(tasks),
      total: tasks.length,
      page: Number(url.searchParams.get('page') ?? 1),
      size: Number(url.searchParams.get('size') ?? 500),
    }))
    return true
  }
  if (/^\/plans\/\d+\/reschedule\/preview$/.test(path)) {
    send(res, 200, envelope({
      previewToken: 'pv_mock',
      expiresInSeconds: 300,
      summary: { changed: 0, conflicts: 0, totalDurationDeltaMinutes: 0 },
      items: [],
      conflicts: [],
      warnings: [],
      metrics: { closureMs: 1, topoMs: 0, forwardMs: 2, serializeMs: 1, totalMs: 9 },
    }))
    return true
  }
  if (/^\/plans\/\d+\/undo\/preview$/.test(path)) {
    send(res, 200, envelope({
      changeSetId: 1,
      previewToken: 'pv_mock',
      expiresInSeconds: 180,
      operatorId: 1,
      operatedAt: new Date().toISOString(),
      cause: 'MANUAL',
      summary: 'MANUAL：0 个任务、0 项变更',
      items: [],
      affectedCount: 0,
      interveningCount: 0,
    }))
    return true
  }
  return false
}

/** 返回一组 vite 插件（只在 dev 模式装载）。
 *
 * <p>{@code MOCK=off} 时不装载：本地要联调真后端（性能测量、接口回归）时，
 * 必须能关掉 Mock，否则所有请求都被拦成本地假数据，测出来的数字与真实系统无关。
 */
export function mockPlugin(): Plugin[] {
  if (process.env.MOCK === 'off') {
    return []
  }
  return [
    {
      name: 'cutplan-mock',
      apply: 'serve',
      configureServer(server) {
        server.middlewares.use((req, res, next) => {
          const url = new URL(req.url ?? '/', 'http://localhost')
          if (!url.pathname.startsWith('/api/')) {
            next()
            return
          }
          if (!handle(res, url)) {
            // 未覆盖的接口回 404，而不是静默返回空：前端要能发现「接口没接」
            send(res, 404, envelope(null, 'E10004', `Mock 未覆盖该接口：${url.pathname}`))
          }
        })
      },
    },
  ]
}
