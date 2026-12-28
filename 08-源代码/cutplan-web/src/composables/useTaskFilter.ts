import { reactive, ref, watch } from 'vue'
import { useTaskStore } from '@/stores/taskStore'
import { needsServerQuery, toServerParams } from '@/utils/taskServerFilter'
import type { TimeRangeKind } from '@/utils/taskServerFilter'
import type { TaskVO } from '@/types'

/**
 * 任务筛选 / 我的视图（需求 4.17.4，切片 S-07）。
 *
 * <p>服务端筛选分页（S-06）尚未落地，这里做的是**前端筛选态**：条件、保存的视图、
 * 列显隐、每页条数统一收在一个控制器里，并按计划存 sessionStorage——
 * 刷新页面后条件还在，不用让用户重选一遍。
 *
 * <p>状态按 planId 注册在模块级：工具栏、甘特视图读的是同一份，各存一份会互相打架。
 */

/** 筛选条件（前端可用字段；服务端筛选落地后可平移成查询参数）。 */
export interface TaskFilter {
  keyword: string
  status: string
  ownerId: string
  stageId: string
  lockedOnly: boolean
  /** 仅里程碑（S-30b）：前端算不准，必须下推服务端。 */
  milestoneOnly: boolean
  /** 仅关键任务（S-30b）：关键标记只有重算后的落库结果。 */
  criticalOnly: boolean
  /** 时间区间（S-30b2）：本周到期/已逾期/本周开始，必须下推服务端（跨页本地算不准）。 */
  timeRange: TimeRangeKind
  /** 每页条数；0 表示不分页（一次展示全部）。 */
  pageSize: number
}

/** 保存的视图（「我的视图」）。 */
export interface TaskView {
  id: string
  name: string
  filter: TaskFilter
}

export interface PersistedState {
  filter: TaskFilter
  views: TaskView[]
  activeViewId: string | null
  hiddenColumns: string[]
}

export const STORAGE_PREFIX = 'cutplan:taskFilter:v1:'

export function defaultFilter(): TaskFilter {
  return {
    keyword: '', status: '', ownerId: '', stageId: '', lockedOnly: false,
    milestoneOnly: false, criticalOnly: false, timeRange: '', pageSize: 0,
  }
}

const TIME_RANGES: readonly string[] = ['dueThisWeek', 'overdue', 'startThisWeek']

/**
 * 归一化存储里读出来的对象。
 *
 * <p>sessionStorage 是用户可改、旧版本也可能留下不同形状的数据：缺字段或类型不对时
 * 退回默认值，绝不能让一个脏值把整个工具栏渲染崩掉。
 */
export function normalizeFilter(raw: unknown): TaskFilter {
  const base = defaultFilter()
  if (!raw || typeof raw !== 'object') {
    return base
  }
  const r = raw as Record<string, unknown>
  base.keyword = typeof r.keyword === 'string' ? r.keyword : ''
  base.status = typeof r.status === 'string' ? r.status : ''
  base.ownerId = typeof r.ownerId === 'string' ? r.ownerId : ''
  base.stageId = typeof r.stageId === 'string' ? r.stageId : ''
  base.lockedOnly = r.lockedOnly === true
  base.milestoneOnly = r.milestoneOnly === true
  base.criticalOnly = r.criticalOnly === true
  // 脏值（存储被改过的旧键/乱写）退回不限，否则会发出后端不认的参数把整页报成 E10001
  base.timeRange = typeof r.timeRange === 'string' && TIME_RANGES.includes(r.timeRange)
    ? r.timeRange as TimeRangeKind
    : ''
  base.pageSize = typeof r.pageSize === 'number' && Number.isFinite(r.pageSize) && r.pageSize > 0
    ? Math.floor(r.pageSize)
    : 0
  return base
}

function normalizeState(raw: unknown): PersistedState {
  const empty: PersistedState = {
    filter: defaultFilter(), views: [], activeViewId: null, hiddenColumns: [],
  }
  if (!raw || typeof raw !== 'object') {
    return empty
  }
  const r = raw as Record<string, unknown>
  const views: TaskView[] = Array.isArray(r.views)
    ? r.views
      .filter((v): v is Record<string, unknown> => !!v && typeof v === 'object')
      .filter((v) => typeof v.id === 'string' && typeof v.name === 'string')
      .map((v) => ({ id: v.id as string, name: v.name as string, filter: normalizeFilter(v.filter) }))
    : []
  return {
    filter: normalizeFilter(r.filter),
    views,
    activeViewId: typeof r.activeViewId === 'string' ? r.activeViewId : null,
    hiddenColumns: Array.isArray(r.hiddenColumns)
      ? r.hiddenColumns.filter((c): c is string => typeof c === 'string')
      : [],
  }
}

export function loadState(planId: number): PersistedState {
  try {
    const raw = globalThis.sessionStorage?.getItem(STORAGE_PREFIX + planId)
    if (!raw) {
      return normalizeState(null)
    }
    return normalizeState(JSON.parse(raw))
  } catch {
    // 存储不可用（隐私模式）、JSON 被改坏：按首次进入处理，不抛
    return normalizeState(null)
  }
}

export function saveState(planId: number, state: PersistedState): void {
  try {
    globalThis.sessionStorage?.setItem(STORAGE_PREFIX + planId, JSON.stringify(state))
  } catch {
    // 写不进去（配额/禁用）只是刷新后不保留，不影响本次使用
  }
}

/** 条件是否为空（空条件不参与过滤，避免「看起来筛了其实是全量」）。 */
export function isEmptyFilter(f: TaskFilter): boolean {
  return !f.keyword.trim() && !f.status && !f.ownerId.trim()
    && !f.stageId.trim() && !f.lockedOnly
}

/**
 * 单条任务是否命中条件。
 *
 * <p>各条件是 and 关系；空条件恒真。关键词匹配名称/任务编号/WBS 编码。
 */
export function matchesFilter(task: TaskVO, f: TaskFilter): boolean {
  const kw = f.keyword.trim().toLowerCase()
  if (kw) {
    const hay = `${task.name ?? ''}\n${task.taskId ?? ''}\n${task.wbsCode ?? ''}`.toLowerCase()
    if (!hay.includes(kw)) {
      return false
    }
  }
  if (f.status && task.status !== f.status) {
    return false
  }
  if (f.ownerId.trim()) {
    const want = Number(f.ownerId.trim())
    // 负数/非数字输入一律不命中：让用户看到「0 条」而不是悄悄当成无条件
    if (!Number.isFinite(want) || task.ownerId !== want) {
      return false
    }
  }
  if (f.stageId.trim()) {
    const want = Number(f.stageId.trim())
    if (!Number.isFinite(want) || task.stageId !== want) {
      return false
    }
  }
  if (f.lockedOnly && !task.timeLocked) {
    return false
  }
  return true
}

/** 控制器：一个计划一份。 */
export interface TaskFilterController {
  state: TaskFilter
  views: TaskView[]
  activeViewId: string | null
  hiddenColumns: string[]
  saveView: (name: string) => TaskView | null
  applyView: (id: string) => boolean
  removeView: (id: string) => void
  reset: () => void
  toggleColumn: (key: string) => void
  isHidden: (key: string) => boolean
  /** 是否在「仅看链路」严格过滤态（4.16，S-10d）。 */
  readonly pathOnly: boolean
  /** 设置「仅看链路」主键集；null 或空数组表示关闭。 */
  setPathFilter: (pks: number[] | null) => void
}

const registry = new Map<number, TaskFilterController>()

let viewSeq = 0

function newViewId(): string {
  viewSeq += 1
  return `v${Date.now().toString(36)}-${viewSeq}`
}

export function useTaskFilter(planId: number): TaskFilterController {
  const existing = registry.get(planId)
  if (existing) {
    return existing
  }
  const persisted = loadState(planId)
  const state = reactive<TaskFilter>(persisted.filter)
  const views = ref<TaskView[]>(persisted.views)
  const activeViewId = ref<string | null>(persisted.activeViewId)
  const hiddenColumns = ref<string[]>(persisted.hiddenColumns)
  /**
   * 「仅看链路」主键集（S-10d）：与筛选条件**合流**成同一个谓词，不另起一套投影。
   *
   * <p>故意不落 sessionStorage：链路是「此刻选中哪个任务」的产物，刷新后任务选择已丢，
   * 若还原成上一条链的行集合，用户会看到一张缺了几乎所有行、又说不清原因的图。
   */
  const pathPks = ref<Set<number> | null>(null)

  function persist(): void {
    saveState(planId, {
      filter: { ...state },
      views: views.value.map((v) => ({ ...v, filter: { ...v.filter } })),
      activeViewId: activeViewId.value,
      hiddenColumns: [...hiddenColumns.value],
    })
  }

  /**
   * 把条件推给任务数据仓：树与甘特都读 store 的 flatRows，过滤只有一处生效。
   *
   * <p>放在控制器里而不是某个视图里：工具栏自己也可能先挂载（或单独出现在别的视图），
   * 若由甘特视图代劳，「条件选上了但列表没动」就会在某些入口静默复现。
   * 没有激活的 Pinia（纯函数单测）时跳过，不把它变成硬依赖。
   */
  /** 上次下推服务端的参数指纹（S-30b）：条件没变就不重复请求。 */
  let lastServerKey = ''

  function syncToStore(): void {
    try {
      const store = useTaskStore()
      const chain = pathPks.value
      const empty = isEmptyFilter(state)
      if (needsServerQuery(state)) {
        const params = toServerParams(state)
        // 页宽要先进 store：loadPlanServer 立刻读它拼 page/size，晚了就按旧页宽取一页
        store.setPageSize(state.pageSize)
        // 链路也算进指纹：「仅看链路」在服务端态下是本地谓词，链路变了要重取重合成
        // 指纹取**条件原值**而不是翻出来的参数：时间区间带 now（S-30b2），
        // 用参数指纹时只要 now 走一秒，同一套条件就会被当成「变了」再打一次请求
        const chainKey = chain ? [...chain].sort((a, b) => a - b).join(',') : ''
        const key = [state.status, state.ownerId, state.stageId, state.lockedOnly,
          state.milestoneOnly, state.criticalOnly, state.timeRange, state.keyword,
          state.pageSize, chainKey].join('\u0000')
        if (key !== lastServerKey) {
          lastServerKey = key
          const extra = chain ? (t: TaskVO) => chain.has(t.taskPk) : null
          void store.loadPlanServer(planId, params, state.keyword, state.ownerId, state.stageId, extra)
        }
        return
      }
      if (lastServerKey !== '') {
        // 从服务端条件退回本地态：必须重新拉全量，否则手里只有上次那一页
        lastServerKey = ''
        void store.loadPlan(planId)
      }
      if (empty && !chain) {
        store.setFilter(null)
      } else {
        // 两个条件 and：链外任务一律不命中；链内任务仍要过筛选条件（条件空则恒真）
        store.setFilter((t: TaskVO) => (chain ? chain.has(t.taskPk) : true)
          && (empty ? true : matchesFilter(t, state)))
      }
      store.setPageSize(state.pageSize)
    } catch {
      // 无 Pinia 上下文：只影响界面联动，不影响条件本身的读写
    }
  }

  // 条件一改就落 sessionStorage：刷新后保持，是这一片的验收要点之一；同时推给行数据
  watch([state, views, activeViewId, hiddenColumns, pathPks], () => {
    persist()
    syncToStore()
  }, { deep: true, immediate: true })

  const controller: TaskFilterController = {
    state,
    get views() {
      return views.value
    },
    set views(next: TaskView[]) {
      views.value = next
    },
    get activeViewId() {
      return activeViewId.value
    },
    set activeViewId(next: string | null) {
      activeViewId.value = next
    },
    get hiddenColumns() {
      return hiddenColumns.value
    },
    saveView(name: string): TaskView | null {
      const trimmed = name.trim()
      if (!trimmed) {
        return null
      }
      const snapshot = { ...state }
      const sameName = views.value.find((v) => v.name === trimmed)
      if (sameName) {
        // 同名覆盖：用户再存一次就是更新，不是又冒出一条重名的
        const updated: TaskView = { id: sameName.id, name: trimmed, filter: snapshot }
        views.value = views.value.map((v) => (v.id === sameName.id ? updated : v))
        activeViewId.value = updated.id
        return updated
      }
      const created: TaskView = { id: newViewId(), name: trimmed, filter: snapshot }
      views.value = [...views.value, created]
      activeViewId.value = created.id
      return created
    },
    applyView(id: string): boolean {
      const view = views.value.find((v) => v.id === id)
      if (!view) {
        return false
      }
      Object.assign(state, defaultFilter(), normalizeFilter(view.filter))
      activeViewId.value = id
      return true
    },
    removeView(id: string): void {
      views.value = views.value.filter((v) => v.id !== id)
      if (activeViewId.value === id) {
        activeViewId.value = null
      }
    },
    reset(): void {
      Object.assign(state, defaultFilter())
      activeViewId.value = null
    },
    toggleColumn(key: string): void {
      hiddenColumns.value = hiddenColumns.value.includes(key)
        ? hiddenColumns.value.filter((k) => k !== key)
        : [...hiddenColumns.value, key]
    },
    isHidden(key: string): boolean {
      return hiddenColumns.value.includes(key)
    },
    get pathOnly() {
      return pathPks.value !== null
    },
    setPathFilter(pks: number[] | null): void {
      if (!pks || pks.length === 0) {
        pathPks.value = null
        return
      }
      pathPks.value = new Set(pks)
    },
  }
  registry.set(planId, controller)
  return controller
}

/** 仅供测试：清空模块级注册表，避免用例之间互相污染。 */
export function __resetTaskFilterRegistry(): void {
  registry.clear()
  viewSeq = 0
}
