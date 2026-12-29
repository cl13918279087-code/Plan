import { request } from './client'
import type { GanttWindowVO, TaskGroupVO, TaskVO } from '@/types'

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

/** 服务端列表包体：后端为兼容大数据量返回 {total, items}，不是裸数组。
 *
 * <p>`groups`（S-06d2）：**未请求分组时字段不存在（undefined），请求了但筛选后无任务时为 `[]`**——
 * 两者不能混，前端据此决定画不画分组区（`[]` 要画「暂无分组」而不是当成没请求）。
 */
interface TaskListBody {
  total: number
  items: TaskVO[]
  groups?: TaskGroupVO[]
}

/** 分组维度（4.17.3）：对外是枚举名，与后端 `TaskGroup.GroupBy` 同值。
 * `customField` 是第 4 维度（S-40b），必须同时传 `groupFieldKey`（列键）。 */
export type TaskGroupBy = 'stage' | 'owner' | 'status' | 'customField'

/**
 * 列表分组小计（S-06d3 用）。
 *
 * <p>走同一个 `/tasks` 端点但只读 `groups`：小计基数是**筛选后的全部任务**（与 total 同基数），
 * 不受分页影响；因此这里显式传 `size=1` 取小包体，不把整页任务白拉一遍。
 * 未请求或后端未下发（旧版本）→ 返回 `null`，由调用方区分「不支持」与「空结果」。
 */
export async function fetchTaskGroups(planId: number,
                                      groupBy: TaskGroupBy,
                                      fieldKey?: string): Promise<TaskGroupVO[] | null> {
  const params: Record<string, string | number> = { groupBy, page: 1, size: 1 }
  // 列键只在自定义字段维度下发：其它维度带上会被后端当多余参数，
  // 而自定义维度漏了就是 E10001（不静默）
  if (groupBy === 'customField') {
    params.groupFieldKey = (fieldKey ?? '').trim()
  }
  const body = await request<TaskListBody>({
    url: `/plans/${planId}/tasks`,
    method: 'GET',
    params,
  })
  return body?.groups ?? null
}

/**
 * 列表查询：整棵树的扇平视图，按 WBS 顺序（甘特取数与导出走这个）。
 *
 * <p>`params`（S-30b）：服务端筛选参数，键名同后端 `TaskListQueryParser`
 * （status/ownerId/stageId/milestone/timeLocked/critical/sort/page/size）。
 * 不传即旧行为（全量、无分页）。带筛选时后端返回的只是**扁平一页**，父节点可能缺席，
 * 调用方必须按「父缺挂虚拟根」处理，不能直接当完整树用。
 */
export async function fetchPlanTasks(planId: number,
                                     params?: Record<string, string>): Promise<TaskVO[]> {
  const body = await fetchPlanTaskPage(planId, params)
  // 后端包了一层对象；这里直接吞成数组，调用方按列表用，免得每处都写 .items
  return body.items
}

/** 服务端列表一页（S-30b3）：`total` 是**筛选后的全量命中数**（不受分页影响），
 *  `items` 只是当前页。分页由服务端切时总数只能取它，不能取本地行数。 */
export interface TaskPageBody {
  total: number
  items: TaskVO[]
}

export async function fetchPlanTaskPage(planId: number,
                                        params?: Record<string, string>): Promise<TaskPageBody> {
  const body = await request<TaskListBody>({
    url: `/plans/${planId}/tasks`,
    method: 'GET',
    params: params ?? {},
  })
  const items = body?.items ?? []
  // total 缺失（旧后端）时退回本页条数，至少不显示 NaN / undefined
  const total = typeof body?.total === 'number' ? body.total : items.length
  return { total, items }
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

/**
 * 4.24 显式清空截止日期（S-14e 的 `DELETE /tasks/{taskPk}/deadline?version=N`）。
 *
 * <p>为什么不走 A-03 的 PATCH：`null` 在 PATCH 里是「本次不改」，靠它清空就会静默失败。
 * 乐观锁 version 必填（同一把锁）；清空成功返回新版本号，调用方须重载再取快照。
 */
export function clearDeadline(taskPk: number, version: number): Promise<unknown> {
  return request<unknown>({
    url: `/tasks/${taskPk}/deadline`,
    method: 'DELETE',
    params: { version },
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
