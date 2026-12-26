import { request } from './client'

/**
 * 任务路径分析接口（需求 V2.0 · 4.16，后端 S-10b，前端 S-10c）。
 *
 * <p>`GET /plans/{planId}/tasks/{taskPk}/path`：祖先前置、后代后继、整条链与链内
 * 关键驱动路径。所有主键按拓扑序（最上游在前），关键标记取自 4.13 同一次逆推，
 * 前端不再判一次关键——两套判据会给出一张自相矛盾的图。
 *
 * <p>链内没有关键任务时 `drivingPath` 为空表（服务端不编造），前端要显示
 * 「未落在关键路径上」而不是画一条假的高亮。
 */
export interface TaskPathView {
  taskPk: number
  ancestors: number[]
  descendants: number[]
  chain: number[]
  drivingPath: number[]
  critical: boolean
  /** 未参与关键路径分析（如未排期）时为 null，不能当成 0。 */
  totalFloatMinutes: number | null
}

/** 取某任务的上下游链路与驱动路径。 */
export function fetchTaskPath(planId: number, taskPk: number): Promise<TaskPathView> {
  return request<TaskPathView>({
    url: `/plans/${planId}/tasks/${taskPk}/path`,
    method: 'GET',
  })
}
