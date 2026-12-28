import { reactive, ref, watch } from 'vue'
import { useTaskStore } from '@/stores/taskStore'
import { needsServerQuery, serverKeyword, toServerParams } from '@/utils/taskServerFilter'
import type { TimeRangeKind } from '@/utils/taskServerFilter'
import type { TaskVO } from '@/types'
import { deletePlanView, fetchPlanViews, savePlanView } from '@/api/planView'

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
  /** 自定义字段筛选（S-36b，4.17.1）：列键必填、值可空（空=该列有值），只能下推服务端。 */
  cfKey: string
  cfValue: string
  /** 每页条数；0 表示不分页（一次展示全部）。 */
  pageSize: number
}

/** 保存的视图（「我的视图」，S-30c3 起由服务端持有）。 */
export interface TaskView {
  /** 服务端视图主键的字符串形式（界面选择框用字符串比对）。 */
  id: string
  name: string
  filter: TaskFilter
}

/**
 * sessionStorage 里保留的部分（S-30c3）：只剩「当前条件」，不再存视图清单。
 *
 * <p>视图是服务端资源（每人一份、跨浏览器可见），本地再存一份副本会在别的机器
 * 保存/删除后变成幽灵条目——点它切换条件却永远删不掉。
 */
export interface PersistedState {
  filter: TaskFilter
  activeViewId: string | null
  hiddenColumns: string[]
}

export const STORAGE_PREFIX = 'cutplan:taskFilter:v1:'

export function defaultFilter(): TaskFilter {
  return {
    keyword: '', status: '', ownerId: '', stageId: '', lockedOnly: false,
    milestoneOnly: false, criticalOnly: false, timeRange: '',
    cfKey: '', cfValue: '', pageSize: 0,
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
  base.cfKey = typeof r.cfKey === 'string' ? r.cfKey : ''
  base.cfValue = typeof r.cfValue === 'string' ? r.cfValue : ''
  base.pageSize = typeof r.pageSize === 'number' && Number.isFinite(r.pageSize) && r.pageSize > 0
    ? Math.floor(r.pageSize)
    : 0
  return base
}

function normalizeState(raw: unknown): PersistedState {
  const empty: PersistedState = {
    filter: defaultFilter(), activeViewId: null, hiddenColumns: [],
  }
  if (!raw || typeof raw !== 'object') {
    return empty
  }
  const r = raw as Record<string, unknown>
  return {
    filter: normalizeFilter(r.filter),
    // 旧版本存过的 views 一律忽略（视图已迁服务端），读出来也不用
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
  /** 保存到服务端（同名覆盖）；空名返回 null，请求失败抛出。 */
  saveView: (name: string) => Promise<TaskView | null>
  applyView: (id: string) => boolean
  /** 删除服务端视图；视图已不存在（E10003）按已删处理，其余失败抛出。 */
  removeView: (id: string) => Promise<void>
  /** 重新拉取服务端视图清单（失败保持现状）。 */
  /** 重新拉服务端视图清单；true=拉到，false=失败（失败保持现状，不抛）。 */
  reloadViews: () => Promise<boolean>
  reset: () => void
  toggleColumn: (key: string) => void
  isHidden: (key: string) => boolean
  /** 是否在「仅看链路」严格过滤态（4.16，S-10d）。 */
  readonly pathOnly: boolean
  /** 设置「仅看链路」主键集；null 或空数组表示关闭。 */
  setPathFilter: (pks: number[] | null) => void
}

const registry = new Map<number, TaskFilterController>()

export function useTaskFilter(planId: number): TaskFilterController {
  const existing = registry.get(planId)
  if (existing) {
    return existing
  }
  const persisted = loadState(planId)
  const state = reactive<TaskFilter>(persisted.filter)
  const views = ref<TaskView[]>([])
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
      activeViewId: activeViewId.value,
      hiddenColumns: [...hiddenColumns.value],
    })
  }

  /**
   * 拉服务端视图清单。
   *
   * <p>失败时**保持现状**不抛：视图下拉空着只是少了个便捷入口，本地筛选条件照样能用；
   * 抛出去会把工具栏渲染打断。当前激活的视图若已不在列表里（别人删了/换账号了）就置空。
   */
  async function reloadViews(): Promise<boolean> {
    try {
      const list = await fetchPlanViews(planId)
      views.value = list.map((v) => ({
        id: String(v.id),
        name: v.name,
        filter: normalizeFilter(v.criteria),
      }))
      if (activeViewId.value && !views.value.some((v) => v.id === activeViewId.value)) {
        activeViewId.value = null
      }
      return true
    } catch {
      // 见方法注释：失败保持现状。返回值给「刷新」入口提示用（不抛，免得打断工具栏渲染）
      return false
    }
  }
  void reloadViews()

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
          state.cfKey, state.cfValue, state.pageSize, chainKey].join('\u0000')
        if (key !== lastServerKey) {
          lastServerKey = key
          const extra = chain ? (t: TaskVO) => chain.has(t.taskPk) : null
          // 已下推的关键词不再交本地残余过滤（否则「本页已命中」又被本地判回 0 条）；
          // 超长关键词（>100 字）服务端拒，原样留给本地过滤，不让用户白查
          const residualKw = serverKeyword(state.keyword) ? '' : state.keyword
          void store.loadPlanServer(planId, params, residualKw, state.ownerId, state.stageId, extra)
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
    reloadViews,
    async saveView(name: string): Promise<TaskView | null> {
      const trimmed = name.trim()
      if (!trimmed) {
        return null
      }
      // 同名覆盖由服务端做（主键不变），本地按返回的主键 upsert：
      // 不能靠自己「先找同名再替换」，否则另一台机器刚存的同名视图会被再插一条
      const saved = await savePlanView(planId, trimmed, { ...state } as unknown as Record<string, unknown>)
      const view: TaskView = {
        id: String(saved.id), name: saved.name, filter: normalizeFilter(saved.criteria),
      }
      const exists = views.value.some((v) => v.id === view.id)
      views.value = exists
        ? views.value.map((v) => (v.id === view.id ? view : v))
        : [...views.value, view]
      activeViewId.value = view.id
      return view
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
    async removeView(id: string): Promise<void> {
      const numeric = Number(id)
      if (!Number.isFinite(numeric) || numeric <= 0) {
        // 非服务端主键（旧版本留在 sessionStorage 的本地 id）：不发请求，只清本地
        views.value = views.value.filter((v) => v.id !== id)
        if (activeViewId.value === id) {
          activeViewId.value = null
        }
        return
      }
      try {
        await deletePlanView(planId, numeric)
      } catch (e) {
        // E10003（不存在/已删/不是本人的）：结果就是「我这边也不该留着」
        if ((e as { code?: string } | null)?.code !== 'E10003') {
          throw e
        }
      }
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
}
