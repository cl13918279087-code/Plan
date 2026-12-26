import { request } from './client'
import type { GanttWindowVO, TaskVO } from '@/types'

/**
 * 任务接口封装（A-01 ~ A-06）。
 *
 * <p>一个模块一个文件：接口散在组件里，改一个路径要翻遍十几个组件。
 */

/** A-01：取某父节点下的一层子任务；不传 parentPk 取顶级。 */
export function fetchChildren(planId: number, parentPk?: number | null): Promise<TaskVO[]> {
  return request<TaskVO[]>({
    url: `/plans/${planId}/tasks/tree`,
    method: 'GET',
    params: parentPk === null || parentPk === undefined ? {} : { parentPk },
  })
}

/** 服务端列表包体：后端为兼容大数据量返回 {total, items}，不是裸数组。 */
interface TaskListBody {
  total: number
  items: TaskVO[]
}

/** 列表查询：整棵树的扇平视图，按 WBS 顺序（甘特取数与导出走这个）。 */
export async function fetchPlanTasks(planId: number): Promise<TaskVO[]> {
  const body = await request<TaskListBody>({ url: `/plans/${planId}/tasks`, method: 'GET' })
  // 后端包了一层对象；这里直接吞成数组，调用方按列表用，免得每处都写 .items
  return body?.items ?? []
}

/** A-03：部分更新任务字段（PATCH 语义，null 表示不改）。 */
export function updateTask(taskPk: number, patch: Record<string, unknown>): Promise<unknown> {
  return request<unknown>({ url: `/tasks/${taskPk}`, method: 'PATCH', data: patch })
}

/**
 * 4.14.2 实际时间动作（S-15b 的 `PATCH /tasks/{taskPk}/actual`）。
 *
 * <p>START/FINISH 是自动打点（时间取服务端时钟，不传 actualStart/actualFinish）；
 * CORRECT 是人工修正，reason 必填（后端 E30227），两个时间传 null 表示清空。
 */
export type ActualAction = 'START' | 'FINISH' | 'CORRECT'

export interface ActualPatch {
  version: number
  action: ActualAction
  actualStart?: string | null
  actualFinish?: string | null
  reason?: string
}

export function patchActual(taskPk: number, patch: ActualPatch): Promise<unknown> {
  return request<unknown>({ url: `/tasks/${taskPk}/actual`, method: 'PATCH', data: patch })
}

/**
 * 4.23 停用/激活（S-16c 的 `PATCH /tasks/{taskPk}/active`）。
 *
 * <p>激活真翻回活动时服务端置 `rescheduleRequired=true`：重算是两步流程，
 * 服务端不得静默接受冲突（4.26/E30413），由调用方按标准预览流程跑一次。
 */
export interface TaskActiveResult {
  taskPk: number
  wbsCode: string
  version: number
  planId: number
  active: boolean
  rescheduleRequired: boolean
}

export function setActive(taskPk: number, version: number,
                          active: boolean): Promise<TaskActiveResult> {
  return request<TaskActiveResult>({
    url: `/tasks/${taskPk}/active`,
    method: 'PATCH',
    data: { version, active },
  })
}

/** A-05：移动 / 升降级。 */
export function moveTask(taskPk: number, newParentPk: number | null, newSortNo: number,
                         expectedVersion: number): Promise<unknown> {
  return request<unknown>({
    url: `/tasks/${taskPk}/move`,
    method: 'POST',
    data: { newParentPk, newSortNo, expectedVersion },
  })
}

/** A-06：批量排序（请求体须给出该父节点下全部子任务的目标顺序）。 */
export function reorderTasks(planId: number, parentPk: number | null,
                             orderedTaskPks: number[]): Promise<unknown> {
  return request<unknown>({
    url: `/plans/${planId}/tasks/reorder`,
    method: 'POST',
    data: { parentPk, orderedTaskPks },
  })
}

/**
 * A-14：甘特视窗数据。
 *
 * <p>甘特不一次性全量加载：按视窗时间范围 + 分页取，横向滚动时按新视窗重新取数，
 * 已加载的留在前端 Map 里不重复请求。
 */
export function fetchGantt(planId: number, viewStart: string, viewEnd: string,
                           page = 1, size = 500): Promise<GanttWindowVO> {
  return request<GanttWindowVO>({
    url: `/plans/${planId}/gantt`,
    method: 'GET',
    params: { viewStart, viewEnd, page, size },
  })
}
