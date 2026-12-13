import { request } from './client'
import type { TaskVO } from '@/types'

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

/** 列表查询：整棵树的扇平视图，按 WBS 顺序（甘特取数与导出走这个）。 */
export function fetchPlanTasks(planId: number): Promise<TaskVO[]> {
  return request<TaskVO[]>({ url: `/plans/${planId}/tasks`, method: 'GET' })
}

/** A-03：部分更新任务字段（PATCH 语义，null 表示不改）。 */
export function updateTask(taskPk: number, patch: Record<string, unknown>): Promise<unknown> {
  return request<unknown>({ url: `/tasks/${taskPk}`, method: 'PATCH', data: patch })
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
