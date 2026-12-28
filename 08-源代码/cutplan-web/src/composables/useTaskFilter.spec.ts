import { beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { createPinia, setActivePinia } from 'pinia'
import {
  STORAGE_PREFIX, __resetTaskFilterRegistry, defaultFilter, isEmptyFilter, loadState,
  matchesFilter, normalizeFilter, useTaskFilter,
} from '@/composables/useTaskFilter'
import { useTaskStore } from '@/stores/taskStore'
import type { TaskVO } from '@/types'

const api = vi.hoisted(() => ({
  fetchPlanViews: vi.fn(),
  savePlanView: vi.fn(),
  deletePlanView: vi.fn(),
}))
vi.mock('@/api/planView', () => api)

/** 让挂起的 Promise 回调（视图清单加载）跑完。 */
async function flush(): Promise<void> {
  await Promise.resolve()
  await Promise.resolve()
  await nextTick()
}

/**
 * 筛选态与「我的视图」（需求 4.17.4，切片 S-07）。
 *
 * <p>钉两类容易静默出错的地方：存储里的脏数据不能让工具栏崩（退回默认值）；
 * 树过滤必须保留命中任务的祖先，否则树断行、树与甘特行号错位。
 */

function task(over: Partial<TaskVO> = {}): TaskVO {
  return {
    taskPk: 1,
    taskId: 'T-0001',
    planId: 7,
    parentPk: null,
    wbsCode: '1',
    sortNo: 1,
    level: 1,
    isSummary: false,
    name: '主机切换',
    stageId: 10,
    systemId: null,
    planStart: null,
    planFinish: null,
    durationMinutes: 60,
    calendarId: null,
    isMilestone: false,
    timeLocked: false,
    constraintType: 'ASAP',
    constraintDate: null,
    status: 'IN_PROGRESS',
    progress: 20,
    ownerId: 5001,
    executorIds: [],
    version: 1,
    ...over,
  }
}

describe('matchesFilter', () => {
  it('空条件恒真，isEmptyFilter 认空白', () => {
    const f = defaultFilter()
    expect(isEmptyFilter(f)).toBe(true)
    expect(isEmptyFilter({ ...f, keyword: '  ' })).toBe(true)
    expect(matchesFilter(task(), f)).toBe(true)
  })

  it('关键词忽略大小写，命中名称/编号/WBS 任一', () => {
    expect(matchesFilter(task(), { ...defaultFilter(), keyword: '主机' })).toBe(true)
    expect(matchesFilter(task(), { ...defaultFilter(), keyword: 't-0001' })).toBe(true)
    expect(matchesFilter(task({ wbsCode: '3.2.1' }), { ...defaultFilter(), keyword: '3.2' })).toBe(true)
    expect(matchesFilter(task(), { ...defaultFilter(), keyword: '不存在的' })).toBe(false)
  })

  it('状态、负责人、阶段、锁定逐项生效且为 and', () => {
    expect(matchesFilter(task(), { ...defaultFilter(), status: 'DONE' })).toBe(false)
    expect(matchesFilter(task(), { ...defaultFilter(), status: 'IN_PROGRESS' })).toBe(true)
    expect(matchesFilter(task(), { ...defaultFilter(), ownerId: '5001' })).toBe(true)
    expect(matchesFilter(task({ ownerId: null }), { ...defaultFilter(), ownerId: '5001' })).toBe(false)
    expect(matchesFilter(task(), { ...defaultFilter(), stageId: '11' })).toBe(false)
    expect(matchesFilter(task(), { ...defaultFilter(), lockedOnly: true })).toBe(false)
    expect(matchesFilter(task({ timeLocked: true }), { ...defaultFilter(), lockedOnly: true })).toBe(true)
    expect(matchesFilter(task({ timeLocked: true }), { ...defaultFilter(), lockedOnly: true, status: 'DONE' }))
      .toBe(false)
  })

  it('负责人填非数字不命中（不当成无条件放行）', () => {
    expect(matchesFilter(task(), { ...defaultFilter(), ownerId: 'abc' })).toBe(false)
    expect(matchesFilter(task(), { ...defaultFilter(), stageId: 'x' })).toBe(false)
  })
})

describe('normalizeFilter / 存储', () => {
  beforeEach(() => {
    sessionStorage.clear()
    __resetTaskFilterRegistry()
  })

  it('脏数据退回默认值', () => {
    expect(normalizeFilter(null)).toEqual(defaultFilter())
    expect(normalizeFilter('oops')).toEqual(defaultFilter())
    const f = normalizeFilter({ keyword: 5, lockedOnly: 'yes', pageSize: -3 })
    expect(f.keyword).toBe('')
    expect(f.lockedOnly).toBe(false)
    expect(f.pageSize).toBe(0)
  })

  it('JSON 损坏时按首次进入处理', () => {
    sessionStorage.setItem(STORAGE_PREFIX + 7, '{bad json')
    expect(loadState(7).filter).toEqual(defaultFilter())
  })

  it('条件改动写入 sessionStorage，重建控制器后仍在（刷新保持）', async () => {
    const ctl = useTaskFilter(7)
    ctl.state.keyword = '核心'
    ctl.state.pageSize = 50
    await nextTick()
    __resetTaskFilterRegistry()
    const again = useTaskFilter(7)
    expect(again.state.keyword).toBe('核心')
    expect(again.state.pageSize).toBe(50)
  })
})

describe('我的视图（S-30c3：服务端持有）', () => {
  beforeEach(() => {
    sessionStorage.clear()
    __resetTaskFilterRegistry()
    api.fetchPlanViews.mockReset().mockResolvedValue([])
    api.savePlanView.mockReset()
    api.deletePlanView.mockReset().mockResolvedValue(undefined)
  })

  it('空名不发请求；保存把条件对象交给服务端并成为当前视图', async () => {
    const ctl = useTaskFilter(7)
    await flush()
    expect(await ctl.saveView('   ')).toBeNull()
    expect(api.savePlanView).not.toHaveBeenCalled()

    ctl.state.status = 'DONE'
    api.savePlanView.mockResolvedValue({ id: 31, name: '已完成', criteria: { status: 'DONE' } })
    const saved = await ctl.saveView('已完成')
    expect(api.savePlanView).toHaveBeenCalledWith(7, '已完成', expect.objectContaining({ status: 'DONE' }))
    expect(saved!.id).toBe('31')
    expect(ctl.activeViewId).toBe('31')
    // 快照不回随之后的条件变化
    ctl.state.status = 'PAUSED'
    expect(ctl.views[0].filter.status).toBe('DONE')
  })

  it('同名覆盖由服务端定主键：返回同一 id 时本地只留一条', async () => {
    api.fetchPlanViews.mockResolvedValue([{ id: 31, name: '常用', criteria: { keyword: 'a' } }])
    const ctl = useTaskFilter(7)
    await flush()
    ctl.state.keyword = 'b'
    api.savePlanView.mockResolvedValue({ id: 31, name: '常用', criteria: { keyword: 'b' } })
    await ctl.saveView('常用')
    expect(ctl.views).toHaveLength(1)
    expect(ctl.views[0].filter.keyword).toBe('b')
  })

  it('视图清单来自服务端：criteria 归一化，脏值退回默认', async () => {
    api.fetchPlanViews.mockResolvedValue([
      { id: 41, name: '锁定', criteria: { lockedOnly: true, timeRange: '乱写', pageSize: -1 } },
    ])
    const ctl = useTaskFilter(7)
    await flush()
    expect(ctl.views).toHaveLength(1)
    expect(ctl.views[0].filter.lockedOnly).toBe(true)
    expect(ctl.views[0].filter.timeRange).toBe('')
    expect(ctl.views[0].filter.pageSize).toBe(0)
    ctl.state.keyword = 'x'
    expect(ctl.applyView('41')).toBe(true)
    expect(ctl.state.keyword).toBe('')
    expect(ctl.state.lockedOnly).toBe(true)
    expect(ctl.applyView('no-such-id')).toBe(false)
  })

  it('拉清单失败不抛、不清掉已有视图', async () => {
    api.fetchPlanViews.mockRejectedValueOnce(new Error('网络断了'))
    const ctl = useTaskFilter(7)
    await flush()
    expect(ctl.views).toHaveLength(0)

    api.fetchPlanViews.mockResolvedValue([{ id: 41, name: '锁定', criteria: {} }])
    await ctl.reloadViews()
    expect(ctl.views).toHaveLength(1)

    api.fetchPlanViews.mockRejectedValueOnce(new Error('又断了'))
    await ctl.reloadViews()
    expect(ctl.views).toHaveLength(1)
  })

  it('reloadViews 以返回值报成败：换机后能拉到别人新增的视图，失败为 false 且不清已有视图', async () => {
    api.fetchPlanViews.mockResolvedValue([{ id: 41, name: '锁定', criteria: { lockedOnly: true } }])
    const ctl = useTaskFilter(7)
    await flush()
    expect(ctl.views.map((v) => v.id)).toEqual(['41'])

    // 打开页面时那一份是快照：显式刷新才看得到另一台机器上新增的视图
    api.fetchPlanViews.mockResolvedValue([
      { id: 41, name: '锁定', criteria: { lockedOnly: true } },
      { id: 42, name: '本周到期', criteria: { timeRange: 'dueThisWeek' } },
    ])
    expect(await ctl.reloadViews()).toBe(true)
    expect(ctl.views.map((v) => v.id)).toEqual(['41', '42'])

    api.fetchPlanViews.mockRejectedValueOnce(new Error('断网'))
    expect(await ctl.reloadViews()).toBe(false)
    expect(ctl.views).toHaveLength(2)
  })

  it('激活视图已不在服务端清单里时置空（别人删了/换了账号）', async () => {
    sessionStorage.setItem(STORAGE_PREFIX + 7, JSON.stringify({
      filter: defaultFilter(), activeViewId: '99', hiddenColumns: [],
    }))
    const ctl = useTaskFilter(7)
    await flush()
    expect(ctl.activeViewId).toBeNull()
  })

  it('删除走服务端：传数字主键，成功后移除并清 activeViewId', async () => {
    api.fetchPlanViews.mockResolvedValue([{ id: 51, name: '临时', criteria: {} }])
    const ctl = useTaskFilter(7)
    await flush()
    ctl.applyView('51')
    await ctl.removeView('51')
    expect(api.deletePlanView).toHaveBeenCalledWith(7, 51)
    expect(ctl.views).toHaveLength(0)
    expect(ctl.activeViewId).toBeNull()
  })

  it('删除遇到 E10003 按已删处理；其他错误抛出并保留条目（不静默丢）', async () => {
    api.fetchPlanViews.mockResolvedValue([
      { id: 51, name: 'A', criteria: {} }, { id: 52, name: 'B', criteria: {} },
    ])
    const ctl = useTaskFilter(7)
    await flush()

    api.deletePlanView.mockRejectedValueOnce(Object.assign(new Error('视图不存在'), { code: 'E10003' }))
    await ctl.removeView('51')
    expect(ctl.views.map((v) => v.id)).toEqual(['52'])

    api.deletePlanView.mockRejectedValueOnce(Object.assign(new Error('系统繁忙'), { code: 'E10005' }))
    await expect(ctl.removeView('52')).rejects.toThrow('系统繁忙')
    expect(ctl.views.map((v) => v.id)).toEqual(['52'])
  })

  it('sessionStorage 只留当前条件，不再存视图清单', async () => {
    api.fetchPlanViews.mockResolvedValue([{ id: 51, name: '临时', criteria: {} }])
    const ctl = useTaskFilter(7)
    await flush()
    expect((loadState(7) as unknown as Record<string, unknown>).views).toBeUndefined()
    const raw = JSON.parse(sessionStorage.getItem(STORAGE_PREFIX + 7) ?? '{}')
    expect(raw.views).toBeUndefined()
    expect(ctl.views).toHaveLength(1)
    // 旧版本留下的 views 读出来也不用（不与服务端清单混成两套）
    sessionStorage.setItem(STORAGE_PREFIX + 8, JSON.stringify({
      filter: defaultFilter(), views: [{ id: 'v1', name: '旧的', filter: {} }], activeViewId: 'v1',
    }))
    expect((loadState(8) as unknown as Record<string, unknown>).views).toBeUndefined()
  })

  it('列显隐切换可往返', () => {
    const ctl = useTaskFilter(7)
    expect(ctl.isHidden('f_cost')).toBe(false)
    ctl.toggleColumn('f_cost')
    expect(ctl.isHidden('f_cost')).toBe(true)
    ctl.toggleColumn('f_cost')
    expect(ctl.isHidden('f_cost')).toBe(false)
  })
})

describe('仅看链路与筛选合流（S-10d）', () => {
  beforeEach(() => {
    sessionStorage.clear()
    __resetTaskFilterRegistry()
    setActivePinia(createPinia())
  })

  function seed() {
    const store = useTaskStore()
    const tasks = [
      task({ taskPk: 1, taskId: 'T-1', parentPk: null, wbsCode: '1', isSummary: true, name: '总' }),
      task({ taskPk: 2, taskId: 'T-2', parentPk: 1, wbsCode: '1.1', name: 'A' }),
      task({ taskPk: 4, taskId: 'T-4', parentPk: 2, wbsCode: '1.1.1', name: 'A1', status: 'DONE' }),
      task({ taskPk: 3, taskId: 'T-3', parentPk: 1, wbsCode: '1.2', name: 'B' }),
    ]
    store.orderedPks = tasks.map(t => t.taskPk)
    store.merge(tasks)
    return store
  }

  it('关闭态不过滤；开启后只剩链内任务，祖先按 store 闭包保留且行序不乱', async () => {
    const store = seed()
    const ctl = useTaskFilter(9)
    await nextTick()
    expect(ctl.pathOnly).toBe(false)
    expect(store.flatRows).toEqual([1, 2, 4, 3])

    // 链 = 4（A1）与 3（B）：2 作为 4 的祖先保留，1 作为共同祖先保留
    ctl.setPathFilter([4, 3])
    await nextTick()
    expect(ctl.pathOnly).toBe(true)
    expect(store.flatRows).toEqual([1, 2, 4, 3])
    expect(store.filteredCount).toBe(4)
  })

  it('链内任务同样要过筛选条件（and，不是二选一）', async () => {
    const store = seed()
    const ctl = useTaskFilter(9)
    ctl.setPathFilter([4, 3])
    ctl.state.keyword = 'b'
    await nextTick()
    // 链内只有 3 命中关键词；4 被关键词剔除
    expect(store.filteredRows).toEqual([1, 3])
    expect(store.flatRows).toEqual([1, 3])
  })

  it('空数组或 null 关闭严格过滤，回到只看筛选条件', async () => {
    const store = seed()
    const ctl = useTaskFilter(9)
    ctl.setPathFilter([4])
    await nextTick()
    expect(store.filteredRows).toEqual([1, 2, 4])

    ctl.setPathFilter([])
    await nextTick()
    expect(ctl.pathOnly).toBe(false)
    expect(store.flatRows).toEqual([1, 2, 4, 3])

    ctl.setPathFilter([3])
    await nextTick()
    ctl.setPathFilter(null)
    await nextTick()
    expect(store.flatRows).toEqual([1, 2, 4, 3])
  })

  it('reset 只清筛选条件，不偷偷退出仅看链路', async () => {
    const store = seed()
    const ctl = useTaskFilter(9)
    ctl.setPathFilter([3])
    ctl.state.status = 'DONE'
    await nextTick()
    ctl.reset()
    await nextTick()
    expect(ctl.pathOnly).toBe(true)
    expect(store.flatRows).toEqual([1, 3])
  })

  it('仅看链路不落 sessionStorage（刷新后不应还原成上一条链）', async () => {
    seed()
    const ctl = useTaskFilter(9)
    ctl.setPathFilter([4])
    await nextTick()
    const raw = sessionStorage.getItem(STORAGE_PREFIX + 9) ?? ''
    expect(raw).not.toContain('path')
    __resetTaskFilterRegistry()
    const again = useTaskFilter(9)
    await nextTick()
    expect(again.pathOnly).toBe(false)
  })
})

describe('store 过滤与分页（树语义）', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  // 1(根) → 2/3；2 → 4
  function seed() {
    const store = useTaskStore()
    const tasks = [
      task({ taskPk: 1, parentPk: null, isSummary: true, name: '根', wbsCode: '1', sortNo: 1 }),
      task({ taskPk: 2, parentPk: 1, isSummary: true, name: '分支甲', wbsCode: '1.1', sortNo: 1, status: 'DONE' }),
      task({ taskPk: 3, parentPk: 1, name: '分支乙', wbsCode: '1.2', sortNo: 2, status: 'NOT_STARTED' }),
      task({ taskPk: 4, parentPk: 2, name: '叶子', wbsCode: '1.1.1', sortNo: 1, status: 'DONE' }),
    ]
    store.orderedPks = tasks.map((t) => t.taskPk)
    store.merge(tasks)
    return store
  }

  it('命中叶子时保留祖先，且不含无关分支', () => {
    const store = seed()
    // 深度优先：1 → 2 → 4 → 3
    expect(store.flatRows).toEqual([1, 2, 4, 3])
    store.setFilter((t) => t.status === 'DONE')
    // 4 命中 → 2、1 作为祖先保留；3 不命中且无命中后代，被剔除
    expect(store.filteredRows).toEqual([1, 2, 4])
    expect(store.filteredCount).toBe(3)
    expect(store.flatRows).toEqual([1, 2, 4])
  })

  it('清掉筛选恢复全量', () => {
    const store = seed()
    store.setFilter((t) => t.status === 'DONE')
    store.setFilter(null)
    expect(store.flatRows).toEqual([1, 2, 4, 3])
  })

  it('分页切片与越界收敛', () => {
    const store = seed()
    store.setPageSize(2)
    expect(store.pageCount).toBe(2)
    expect(store.flatRows).toEqual([1, 2])
    store.setPage(1)
    expect(store.flatRows).toEqual([4, 3])
    store.setPage(99)
    expect(store.page).toBe(1)
    store.setPage(-5)
    expect(store.page).toBe(0)
  })

  it('改条件或改每页条数都回到第一页', () => {
    const store = seed()
    store.setPageSize(2)
    store.setPage(1)
    store.setPageSize(1)
    expect(store.page).toBe(0)
    store.setPage(2)
    store.setFilter((t) => t.status === 'DONE')
    expect(store.page).toBe(0)
    // 过滤后只剩 3 行，第 0 页照常给出切片
    expect(store.flatRows).toEqual([1])
  })

  it('过滤后行数变少导致页码越界时按最后一页兜底', () => {
    const store = seed()
    store.setPageSize(2)
    store.setPage(1)
    store.setFilter((t) => t.status === 'NOT_STARTED')
    // setFilter 已归零；直接绕过动作制造越界，确认 computed 不返回空页
    store.page = 1
    expect(store.flatRows).toEqual([1, 3])
  })
})

describe('服务端筛选切换（S-30b）', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    __resetTaskFilterRegistry()
  })

  it('勾选「仅里程碑」下推服务端；取消后退回全量并恢复本地过滤', async () => {
    const store = useTaskStore()
    const server = vi.spyOn(store, 'loadPlanServer').mockResolvedValue(undefined)
    const full = vi.spyOn(store, 'loadPlan').mockResolvedValue(undefined)
    const ctl = useTaskFilter(91)
    // 初始为本地态：一次都不该打服务端
    expect(server).not.toHaveBeenCalled()
    const callsBefore = full.mock.calls.length

    ctl.state.milestoneOnly = true
    await nextTick()
    expect(server).toHaveBeenCalledWith(91, { milestone: 'true' }, '', '', '', null)

    // 页宽属于服务端参数（S-30b3）：改了必须重取一页，且页宽先落到 store 再取数
    const times = server.mock.calls.length
    const sizeCall = vi.spyOn(store, 'setPageSize')
    ctl.state.pageSize = 50
    await nextTick()
    expect(server.mock.calls.length).toBe(times + 1)
    expect(sizeCall).toHaveBeenCalledWith(50)
    expect(sizeCall.mock.invocationCallOrder[0])
      .toBeLessThan(server.mock.invocationCallOrder[times])

    // 条件与页宽都没变时不重复请求
    await nextTick()
    expect(server.mock.calls.length).toBe(times + 1)

    ctl.state.milestoneOnly = false
    await nextTick()
    expect(full.mock.calls.length).toBe(callsBefore + 1)
  })

  it('时间区间下推服务端且不因 now 走秒而重复请求；脏值归一为不限', async () => {
    const store = useTaskStore()
    const server = vi.spyOn(store, 'loadPlanServer').mockResolvedValue(undefined)
    vi.spyOn(store, 'loadPlan').mockResolvedValue(undefined)
    const ctl = useTaskFilter(92)

    ctl.state.timeRange = 'overdue'
    await nextTick()
    expect(server).toHaveBeenCalledTimes(1)
    const params = server.mock.calls[0]![1]
    // 参数名必须与后端 TaskListQueryParser 一致，值必须是带偏移的 ISO（裸本地时间会报 E10001）
    expect(Object.keys(params)).toEqual(['deadlineTo'])
    expect(params.deadlineTo).toMatch(/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}[+-]\d{2}:\d{2}$/)

    // 条件没变：即使 now 已经不是上一秒，也不得再打一次请求
    await new Promise((r) => setTimeout(r, 5))
    await nextTick()
    expect(server).toHaveBeenCalledTimes(1)

    ctl.state.timeRange = 'startThisWeek'
    await nextTick()
    expect(server).toHaveBeenCalledTimes(2)
    expect(Object.keys(server.mock.calls[1]![1])).toEqual(['startFrom', 'startTo'])
  })

  it('关键词随条件下推服务端且不再交本地残余过滤；超长关键词不推、留本地（S-32b）', async () => {
    const store = useTaskStore()
    const server = vi.spyOn(store, 'loadPlanServer').mockResolvedValue(undefined)
    vi.spyOn(store, 'loadPlan').mockResolvedValue(undefined)
    const ctl = useTaskFilter(93)

    // 关键词单独不切服务端（本地态已载全量），跟着里程碑条件一起下推
    ctl.state.milestoneOnly = true
    ctl.state.keyword = ' 验收 '
    await nextTick()
    const call = server.mock.calls[server.mock.calls.length - 1]!
    expect(call[1]).toEqual({ milestone: 'true', keyword: '验收' })
    // 已下推的关键词不能再交本地残余过滤（服务端已按同口径筛过，再判一次会误杀）
    expect(call[2]).toBe('')

    // 超 100 字：服务端会判 E10001 把整页打成空表，故不推，原样留本地过滤
    ctl.state.keyword = 'x'.repeat(101)
    await nextTick()
    const over = server.mock.calls[server.mock.calls.length - 1]!
    expect(over[1]).toEqual({ milestone: 'true' })
    expect(over[2]).toBe('x'.repeat(101))
  })

  it('存储里的非法时间区间退回不限（不让脏值把整页打成 E10001）', () => {
    const restored = normalizeFilter({ timeRange: 'nextMonth' })
    expect(restored.timeRange).toBe('')
    expect(normalizeFilter({}).timeRange).toBe('')
    expect(normalizeFilter({ timeRange: 'dueThisWeek' }).timeRange).toBe('dueThisWeek')
  })

  it('自定义字段条件（S-36b）：默认空、旧存储兼容、翻转成服务端参数且改值会重取', async () => {
    expect(defaultFilter().cfKey).toBe('')
    expect(defaultFilter().cfValue).toBe('')
    // 旧视图/旧 sessionStorage 没有这两个键：补空，不能 undefined 进模板
    expect(normalizeFilter({}).cfKey).toBe('')
    expect(normalizeFilter({ cfKey: 5, cfValue: null }).cfKey).toBe('')
    expect(normalizeFilter({ cfKey: 'vendor', cfValue: '华为' })).toMatchObject({ cfKey: 'vendor', cfValue: '华为' })

    const store = useTaskStore()
    const server = vi.spyOn(store, 'loadPlanServer').mockResolvedValue(undefined)
    vi.spyOn(store, 'loadPlan').mockResolvedValue(undefined)
    const ctl = useTaskFilter(995)

    // 只填列键：该列有值即可命中，不传 cfValue
    ctl.state.cfKey = ' vendor '
    await nextTick()
    expect(server).toHaveBeenCalledWith(995, { cfKey: 'vendor' }, '', '', '', null)

    // 改值必须重取（指纹漏了 cfValue 会继续显示上一次的结果）
    const times = server.mock.calls.length
    ctl.state.cfValue = '华为'
    await nextTick()
    expect(server.mock.calls.length).toBe(times + 1)
    expect(server.mock.calls[times]![1]).toEqual({ cfKey: 'vendor', cfValue: '华为' })

    // 清空列键：退回本地态并重拉全量（否则手里只有上次那一页）
    const full = vi.spyOn(store, 'loadPlan')
    const before = full.mock.calls.length
    ctl.state.cfKey = ''
    ctl.state.cfValue = ''
    await nextTick()
    expect(full.mock.calls.length).toBe(before + 1)
  })
})
