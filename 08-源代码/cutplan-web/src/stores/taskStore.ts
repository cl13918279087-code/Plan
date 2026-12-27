import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { fetchChildren, fetchGantt, fetchPlanTasks } from '@/api/task'
import { attachOrphans, residualFilter } from '@/utils/taskServerFilter'
import type { GanttDependencyVO, TaskVO } from '@/types'

/**
 * 任务数据仓（设计 §9.2）。
 *
 * <p>任务数据只存一份：{@code byId} 是唯一数据源，树结构与排序索引都由它派生。
 * 同时维护「树结构」和「扁平数组」两份，任何一次增删改都要双写，必然出现不一致；
 * 派生结构的重算成本很低（5000 行约 2ms），用 {@code computed} 缓存即可。
 *
 * <p>{@code flatRows} 是**当前展开状态下的可见行顺序**：甘特与任务树共用它，
 * 两边天然对齐，不会出现「树里第三行和甘特第三行不是同一个任务」。
 */
export const useTaskStore = defineStore('task', () => {
  /** 唯一数据源：任务主键 → 任务。 */
  const byId = ref(new Map<number, TaskVO>())
  /** 父主键 → 子任务主键数组（已排序）；顶级用 0。 */
  const childrenIndex = ref(new Map<number, number[]>())
  /** 折叠掉的任务主键。 */
  const collapsed = ref(new Set<number>())
  /** 本地未提交的编辑。 */
  const dirtyIds = ref(new Set<number>())
  /** 有未处理冲突的任务主键（重算预览返回的 conflicts）。 */
  const conflictPks = ref(new Set<number>())
  /** 依赖：前置 pk → 后继 pk 列表（依赖线按它画）。 */
  const dependencies = ref(new Map<number, number[]>())
  /**
   * 关键依赖边集合（4.13.3，S-30a2）：键 `前置pk→后继pk`。
   *
   * <p>与 dependencies 分开存：后者是纯几何（每条依赖都画线），
   * 前者是视觉标记。窗口是全量覆盖的，每次 setDependencies 整体重建，
   * 否则上一次视窗的关键边会粘在新视窗的线上。
   */
  const criticalDependencies = ref(new Set<string>())
  /** 全部已加载任务的主键顺序（按 WBS）。 */
  const orderedPks = ref<number[]>([])

  /**
   * 当前展开状态下的可见行顺序（未过滤、未分页的原始行序）。
   *
   * <p>筛选（S-07 前端态）只在它之上做投影：命中的任务连同其祖先一起保留，
   * 否则子任务被筛出来时父节点不见了，树会断成一片、行号也对不上。
   */
  const rawRows = computed<number[]>(() => {
    const rows: number[] = []
    const walk = (parentKey: number): void => {
      const children = childrenIndex.value.get(parentKey) ?? []
      for (const pk of children) {
        rows.push(pk)
        if (!collapsed.value.has(pk)) {
          walk(pk)
        }
      }
    }
    walk(0)
    return rows
  })

  /** 筛选谓词；null 表示不过滤。 */
  const filterPredicate = ref<((task: TaskVO) => boolean) | null>(null)
  /** 每页条数；0 表示不分页。 */
  const pageSize = ref(0)
  /** 当前页（从 0 起）。 */
  const page = ref(0)

  /** 过滤后的行（分页前），分页控件与总数展示都读它。 */
  const filteredRows = computed<number[]>(() => {
    const pred = filterPredicate.value
    if (!pred) {
      return rawRows.value
    }
    // 祖先闭包：自底向上标记「自己命中或有后代命中」的节点
    const kept = new Set<number>()
    const mark = (pk: number): boolean => {
      const task = byId.value.get(pk)
      let any = task ? pred(task) : false
      for (const child of childrenIndex.value.get(pk) ?? []) {
        // 不短路：每个子树都要走一遍才能把命中的后代都标上
        if (mark(child)) {
          any = true
        }
      }
      if (any) {
        kept.add(pk)
      }
      return any
    }
    mark(0)
    return rawRows.value.filter((pk) => kept.has(pk))
  })

  /** 当前页码条数上限（工具条展示「第 x / y 页」用）。 */
  const pageCount = computed<number>(() =>
    (pageSize.value > 0 ? Math.max(1, Math.ceil(filteredRows.value.length / pageSize.value)) : 1))

  /** 当前展开状态下的可见行顺序（派生；已套用筛选与分页）。 */
  const flatRows = computed<number[]>(() => {
    if (pageSize.value <= 0) {
      return filteredRows.value
    }
    // 过滤后行数变少时页码可能越界，按最后一页兜底而不是给一屏空白
    const safePage = Math.min(page.value, pageCount.value - 1)
    const from = safePage * pageSize.value
    return filteredRows.value.slice(from, from + pageSize.value)
  })

  /** 过滤后总条数（分页前）。 */
  const filteredCount = computed<number>(() => filteredRows.value.length)

  /** 设置筛选谓词；条件变了页码必须回到第一页。 */
  function setFilter(pred: ((task: TaskVO) => boolean) | null): void {
    filterPredicate.value = pred
    page.value = 0
  }

  /** 设置每页条数（0 = 不分页）。 */
  function setPageSize(size: number): void {
    pageSize.value = size > 0 ? Math.floor(size) : 0
    page.value = 0
  }

  /** 翻页；越界值收敛到 [0, pageCount-1]。 */
  function setPage(next: number): void {
    if (!Number.isFinite(next)) {
      return
    }
    page.value = Math.min(Math.max(0, Math.floor(next)), pageCount.value - 1)
  }

  /** 任务总数（派生）。 */
  const total = computed(() => byId.value.size)

  /** 按主键取任务。 */
  function get(pk: number): TaskVO | undefined {
    return byId.value.get(pk)
  }

  /** 合并一批任务进唯一数据源，并重建排序索引。 */
  function merge(tasks: TaskVO[]): void {
    const next = new Map(byId.value)
    for (const task of tasks) {
      next.set(task.taskPk, task)
    }
    byId.value = next
    rebuildIndex()
  }

  /** 重建「父 → 子」索引与全局顺序。 */
  function rebuildIndex(): void {
    const index = new Map<number, number[]>()
    for (const pk of orderedPks.value) {
      const task = byId.value.get(pk)
      if (!task) {
        continue
      }
      const parentKey = task.parentPk ?? 0
      const bucket = index.get(parentKey)
      if (bucket) {
        bucket.push(pk)
      } else {
        index.set(parentKey, [pk])
      }
    }
    childrenIndex.value = index
  }

  /** 加载整棵计划（一次性取全，供甘特与表格使用）。 */
  async function loadPlan(planId: number): Promise<void> {
    const tasks = await fetchPlanTasks(planId)
    byId.value = new Map(tasks.map((t) => [t.taskPk, t]))
    orderedPks.value = tasks.map((t) => t.taskPk)
    rebuildIndex()
  }

  /**
   * 服务端筛选取数（S-30b）：带 params 只拿**一页扁平行**。
   *
   * <p>三条硬约束：父缺的行挂虚拟根（否则一行不显示）；关键词/非法数字留在本地残余过滤；
   * 晚到的响应必须丢弃（条件改得快时后发先至会把旧结果盖回去）。
   */
  let serverSeq = 0
  async function loadPlanServer(planId: number, params: Record<string, string>,
                                kw = '', ownerId = '', stageId = ''): Promise<void> {
    serverSeq += 1
    const mine = serverSeq
    const tasks = await fetchPlanTasks(planId, params)
    if (mine !== serverSeq) {
      return
    }
    const rows = attachOrphans(tasks)
    byId.value = new Map(rows.map((t) => [t.taskPk, t]))
    orderedPks.value = rows.map((t) => t.taskPk)
    rebuildIndex()
    filterPredicate.value = residualFilter(kw, ownerId, stageId)
    page.value = 0
  }

  /** 懒加载一层子节点（A-01）。 */
  async function loadChildren(planId: number, parentPk: number | null): Promise<void> {
    const children = await fetchChildren(planId, parentPk)
    merge(children)
    for (const child of children) {
      if (!orderedPks.value.includes(child.taskPk)) {
        orderedPks.value.push(child.taskPk)
      }
    }
    rebuildIndex()
  }

  /** 折叠 / 展开。 */
  function toggle(pk: number): void {
    const next = new Set(collapsed.value)
    if (next.has(pk)) {
      next.delete(pk)
    } else {
      next.add(pk)
    }
    collapsed.value = next
  }

  /** 标记本地未提交的编辑。 */
  function markDirty(pk: number): void {
    const next = new Set(dirtyIds.value)
    next.add(pk)
    dirtyIds.value = next
  }

  /**
   * 记录冲突任务。
   *
   * <p>冲突来自重算预览的返回（锁定节点被上游挤掉等）：
   * 任务本身没坏，但需要人看一眼，所以画红色角标而不改颜色。
   */
  function setConflicts(pks: number[]): void {
    conflictPks.value = new Set(pks)
  }

  /** 清掉已提交的脏标记。 */
  function clearDirty(pk: number): void {
    const next = new Set(dirtyIds.value)
    next.delete(pk)
    dirtyIds.value = next
  }

  /**
   * 记录依赖。
   *
   * <p>按前置分组：画依赖线时要从前置的出端出发找后继，分好组就不用每次遍历全表。
   */
  function setDependencies(list: GanttDependencyVO[]): void {
    const map = new Map<number, number[]>()
    const critical = new Set<string>()
    for (const dependency of list) {
      const bucket = map.get(dependency.predecessorId)
      if (bucket) {
        bucket.push(dependency.successorId)
      } else {
        map.set(dependency.predecessorId, [dependency.successorId])
      }
      if (dependency.isCritical === true) {
        critical.add(depKey(dependency.predecessorId, dependency.successorId))
      }
    }
    dependencies.value = map
    criticalDependencies.value = critical
  }

  /** 某条依赖是否关键（缺省非关键）。 */
  function isCriticalDep(predecessorPk: number, successorPk: number): boolean {
    return criticalDependencies.value.has(depKey(predecessorPk, successorPk))
  }

  /**
   * 取甘特视窗数据（A-14）。
   *
   * <p>甘特不一次性全量加载：按视窗取数，横向滚动时按新视窗重新取，
   * 已加载的留在 Map 里不重复请求。
   *
   * <p><b>只更新排程相关字段</b>：甘特视窗返回的字段比任务列表少（没有负责人、
   * 执行人、成本等），如果整条覆盖，树里已经加载出来的这些字段就被抹成空了——
   * 而空值和「真的没有」在界面上长得一模一样，现场没法分辨。
   * 视窗里出现、但树里还没有的任务也<b>不入树</b>：行模型归任务树管，
   * 树没展开的行不该出现在甘特上（否则左右两栏的行就对不上了）。
   */
  async function loadGantt(planId: number, viewStart: string, viewEnd: string,
                            page = 1, size = 500): Promise<void> {
    const window = await fetchGantt(planId, viewStart, viewEnd, page, size)
    for (const task of window.tasks) {
      const existing = byId.value.get(task.taskPk)
      if (!existing) {
        continue
      }
      byId.value.set(task.taskPk, {
        ...existing,
        planStart: task.planStart,
        planFinish: task.planFinish,
        durationMinutes: task.durationMinutes,
        progress: task.progress,
        status: task.status,
        version: task.version,
        // 关键路径标红（4.13.3，S-30a）：窗口是这两个派生字段的唯一来源。
        // 服务端尚未下发（旧版本）时按非关键处理，不能留着树里旧值误导颜色。
        isCritical: task.isCritical === true,
        totalFloatMinutes: task.totalFloatMinutes ?? null,
      })
    }
    setDependencies(window.dependencies)
  }

  /** 清空（切换计划时调用）。 */
  function reset(): void {
    byId.value = new Map()
    childrenIndex.value = new Map()
    collapsed.value = new Set()
    dirtyIds.value = new Set()
    conflictPks.value = new Set()
    dependencies.value = new Map()
    criticalDependencies.value = new Set()
    orderedPks.value = []
    filterPredicate.value = null
    pageSize.value = 0
    page.value = 0
  }

  return {
    byId, childrenIndex, collapsed, dirtyIds, conflictPks, dependencies, criticalDependencies, orderedPks,
    flatRows, rawRows, filteredRows, filteredCount, pageCount, page,
    total,
    setFilter, setPageSize, setPage,
    get, merge, rebuildIndex, loadPlan, loadPlanServer, loadGantt, loadChildren, toggle,
    markDirty, clearDirty,
    setConflicts, setDependencies, isCriticalDep, reset,
  }
})

/** 依赖边键：前置→后继（单向，FS-only）。 */
export function depKey(predecessorPk: number, successorPk: number): string {
  return `${predecessorPk}→${successorPk}`
}
