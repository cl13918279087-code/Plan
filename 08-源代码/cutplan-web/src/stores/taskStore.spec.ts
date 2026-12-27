import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useTaskStore } from '@/stores/taskStore'
import type { GanttTaskVO, GanttWindowVO } from '@/types'

/**
 * 甘特视窗取数（A-14）的行为约束。
 *
 * <p>盯的是**别把树里已有的信息抹掉**：甘特视窗返回的字段比任务列表少，
 * 整条覆盖会把负责人、执行人清成空——而空值和「真的没填」在界面上长得一样，
 * 现场分不出来。这里把它钉死。
 */

const api = vi.hoisted(() => ({ fetchGantt: vi.fn(), fetchPlanTasks: vi.fn() }))

vi.mock('@/api/task', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/task')>()
  return {
    ...actual,
    fetchGantt: api.fetchGantt,
    fetchPlanTasks: api.fetchPlanTasks,
  }
})

function taskVO(overrides: Partial<GanttTaskVO> = {}): GanttTaskVO {
  return {
    taskPk: 1001,
    taskId: '000001',
    parentPk: null,
    wbsCode: '1',
    level: 1,
    isSummary: false,
    isMilestone: false,
    timeLocked: false,
    name: '任务 1',
    planStart: '2026-12-20T00:00:00Z',
    planFinish: '2026-12-20T01:00:00Z',
    durationMinutes: 60,
    progress: 0,
    status: 'NOT_STARTED',
    version: 3,
    ...overrides,
  }
}

function windowVO(overrides: Partial<GanttWindowVO> = {}): GanttWindowVO {
  return {
    planId: 1,
    tasks: [],
    dependencies: [],
    total: 0,
    page: 1,
    size: 500,
    ...overrides,
  }
}

describe('甘特视窗取数', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    api.fetchGantt.mockReset()
  })

  it('只更新排程字段，不抹掉树里已有的负责人与执行人', async () => {
    const store = useTaskStore()
    store.merge([{
      taskPk: 1001,
      taskId: '000001',
      planId: 1,
      parentPk: null,
      wbsCode: '1',
      sortNo: 1,
      level: 1,
      isSummary: false,
      name: '任务 1',
      stageId: null,
      systemId: null,
      planStart: '2026-12-20T00:00:00Z',
      planFinish: '2026-12-20T01:00:00Z',
      durationMinutes: 60,
      calendarId: null,
      isMilestone: false,
      timeLocked: false,
      constraintType: 'ASAP',
      constraintDate: null,
      status: 'NOT_STARTED',
      progress: 0,
      ownerId: 1001,
      executorIds: [1002],
      version: 3,
    }])

    api.fetchGantt.mockResolvedValue(windowVO({
      tasks: [taskVO({ progress: 50, status: 'IN_PROGRESS', version: 4 })],
    }))

    await store.loadGantt(1, '2026-12-20T00:00:00Z', '2026-12-21T00:00:00Z')

    const task = store.get(1001)
    expect(task?.ownerId).toBe(1001)
    expect(task?.executorIds).toEqual([1002])
    // 排程字段按视窗数据更新
    expect(task?.progress).toBe(50)
    expect(task?.status).toBe('IN_PROGRESS')
    expect(task?.version).toBe(4)
  })

  it('关键标记与总时差随视窗回填；视图未下发时按非关键（不能留旧值）', async () => {
    const store = useTaskStore()
    store.merge([{
      taskPk: 1001,
      taskId: '000001',
      planId: 1,
      parentPk: null,
      wbsCode: '1',
      sortNo: 1,
      level: 1,
      isSummary: false,
      name: '任务 1',
      stageId: null,
      systemId: null,
      planStart: '2026-12-20T00:00:00Z',
      planFinish: '2026-12-20T01:00:00Z',
      durationMinutes: 60,
      calendarId: null,
      isMilestone: false,
      timeLocked: false,
      constraintType: 'ASAP',
      constraintDate: null,
      status: 'NOT_STARTED',
      progress: 0,
      ownerId: 1001,
      executorIds: [],
      version: 3,
    }])
    api.fetchGantt.mockResolvedValue(windowVO({
      tasks: [taskVO({ isCritical: true, totalFloatMinutes: 0, version: 4 })],
    }))

    await store.loadGantt(1, '2026-12-20T00:00:00Z', '2026-12-21T00:00:00Z')
    expect(store.get(1001)?.isCritical).toBe(true)
    expect(store.get(1001)?.totalFloatMinutes).toBe(0)

    // 第二轮视窗未带这两个字段（旧服务端/未重算）→ 必须清成非关键，不能沿用旧 true
    api.fetchGantt.mockResolvedValue(windowVO({ tasks: [taskVO({ version: 5 })] }))
    await store.loadGantt(1, '2026-12-20T00:00:00Z', '2026-12-21T00:00:00Z')
    expect(store.get(1001)?.isCritical).toBe(false)
    expect(store.get(1001)?.totalFloatMinutes).toBeNull()
  })

  it('视窗里有、树里没有的任务不入树：行模型归任务树管', async () => {
    const store = useTaskStore()
    api.fetchGantt.mockResolvedValue(windowVO({ tasks: [taskVO()] }))

    await store.loadGantt(1, '2026-12-20T00:00:00Z', '2026-12-21T00:00:00Z')

    expect(store.get(1001)).toBeUndefined()
    expect(store.flatRows).toHaveLength(0)
  })

  it('依赖按前置分组，供依赖层直接遍历', async () => {
    const store = useTaskStore()
    api.fetchGantt.mockResolvedValue(windowVO({
      dependencies: [
        { depId: 1, predecessorId: 1001, successorId: 1002, depType: 'FS', lagMinutes: 0 },
        { depId: 2, predecessorId: 1001, successorId: 1003, depType: 'FS', lagMinutes: 0 },
        { depId: 3, predecessorId: 1002, successorId: 1003, depType: 'FS', lagMinutes: 30 },
      ],
    }))

    await store.loadGantt(1, '2026-12-20T00:00:00Z', '2026-12-21T00:00:00Z')

    expect(store.dependencies.get(1001)).toEqual([1002, 1003])
    expect(store.dependencies.get(1002)).toEqual([1003])
    expect(store.dependencies.size).toBe(2)
  })

  it('关键依赖边按窗口整体重建，旧关键边不残留；reset 清空', async () => {
    const store = useTaskStore()
    api.fetchGantt.mockResolvedValue(windowVO({
      dependencies: [
        { depId: 1, predecessorId: 1001, successorId: 1002, depType: 'FS', lagMinutes: 0,
          isCritical: true },
        { depId: 2, predecessorId: 1001, successorId: 1003, depType: 'FS', lagMinutes: 0 },
      ],
    }))

    await store.loadGantt(1, '2026-12-20T00:00:00Z', '2026-12-21T00:00:00Z')
    expect(store.isCriticalDep(1001, 1002)).toBe(true)
    expect(store.isCriticalDep(1001, 1003)).toBe(false)
    // 方向敏感：反过来不算
    expect(store.isCriticalDep(1002, 1001)).toBe(false)

    api.fetchGantt.mockResolvedValue(windowVO({
      dependencies: [
        { depId: 2, predecessorId: 1001, successorId: 1003, depType: 'FS', lagMinutes: 0 },
      ],
    }))
    await store.loadGantt(1, '2026-12-20T00:00:00Z', '2026-12-21T00:00:00Z')
    expect(store.isCriticalDep(1001, 1002)).toBe(false)
    expect(store.criticalDependencies.size).toBe(0)

    api.fetchGantt.mockResolvedValue(windowVO({
      dependencies: [
        { depId: 1, predecessorId: 1001, successorId: 1002, depType: 'FS', lagMinutes: 0,
          isCritical: true },
      ],
    }))
    await store.loadGantt(1, '2026-12-20T00:00:00Z', '2026-12-21T00:00:00Z')
    store.reset()
    expect(store.criticalDependencies.size).toBe(0)
  })

  it('请求参数带上视窗与分页', async () => {
    const store = useTaskStore()
    api.fetchGantt.mockResolvedValue(windowVO())

    await store.loadGantt(7, '2026-12-20T00:00:00Z', '2026-12-21T00:00:00Z', 2, 300)

    expect(api.fetchGantt).toHaveBeenCalledWith(7, '2026-12-20T00:00:00Z',
      '2026-12-21T00:00:00Z', 2, 300)
  })
})

/** 服务端筛选（S-30b）：服务端只给扁平一页，前端不能当成完整树。 */
describe('服务端筛选取数 loadPlanServer', () => {
  function row(pk: number, parentPk: number | null, name = `任务${pk}`) {
    return { ...taskVO({ taskPk: pk, parentPk, name, wbsCode: `${pk}` }) }
  }

  it('父不在本页的行挂虚拟根后仍可见（否则筛选看起来「筛没了」）', async () => {
    const store = useTaskStore()
    api.fetchPlanTasks.mockResolvedValue([row(10, 9), row(11, 10), row(12, null)])

    await store.loadPlanServer(1, { milestone: 'true' })

    expect(api.fetchPlanTasks).toHaveBeenCalledWith(1, { milestone: 'true' })
    expect(store.get(10)?.parentPk).toBe(0)
    expect(store.get(11)?.parentPk).toBe(10)
    expect(store.flatRows).toContain(10)
    expect(store.flatRows).toContain(11)
  })

  it('后发先至的旧响应被丢弃，不覆盖新条件的结果', async () => {
    const store = useTaskStore()
    let resolveFirst: (v: unknown) => void = () => {}
    api.fetchPlanTasks.mockImplementationOnce(() => new Promise((r) => { resolveFirst = r }))
    api.fetchPlanTasks.mockResolvedValueOnce([row(21, null)])

    const first = store.loadPlanServer(1, { critical: 'true' })
    await store.loadPlanServer(1, { milestone: 'true' })
    resolveFirst([row(99, null)])
    await first

    expect(store.get(21)).toBeTruthy()
    expect(store.get(99)).toBeUndefined()
  })

  it('关键词仍在本地残余过滤（服务端没有 keyword 参数）', async () => {
    const store = useTaskStore()
    api.fetchPlanTasks.mockResolvedValue([row(31, null, '上线验收'), row(32, null, '需求评审')])

    await store.loadPlanServer(1, { milestone: 'true' }, '验收')

    expect(store.flatRows).toEqual([31])
    expect(store.page).toBe(0)
  })
})
