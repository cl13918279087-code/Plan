import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { fetchChildren, fetchPlanTasks } from '@/api/task'
import type { TaskVO } from '@/types'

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
  /** 全部已加载任务的主键顺序（按 WBS）。 */
  const orderedPks = ref<number[]>([])

  /** 当前展开状态下的可见行顺序（派生）。 */
  const flatRows = computed<number[]>(() => {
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

  /** 清空（切换计划时调用）。 */
  function reset(): void {
    byId.value = new Map()
    childrenIndex.value = new Map()
    collapsed.value = new Set()
    dirtyIds.value = new Set()
    conflictPks.value = new Set()
    orderedPks.value = []
  }

  return {
    byId, childrenIndex, collapsed, dirtyIds, conflictPks, orderedPks,
    flatRows, total,
    get, merge, rebuildIndex, loadPlan, loadChildren, toggle, markDirty, clearDirty,
    setConflicts, reset,
  }
})
