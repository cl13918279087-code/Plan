import { request } from './client'

/**
 * 我的视图接口（需求 4.17.4，切片 S-30c3；对接后端 S-30c2 的
 * `GET/POST /api/v1/plans/{planId}/views` 与 `DELETE .../views/{viewId}`）。
 *
 * <p>三个动作：列本人视图、保存（同名覆盖，主键不变）、删除。没有 PUT：
 * 保存就是 upsert，前端只维护一条调用路径。
 *
 * <p>{@code criteria} 是 **JSON 对象**（后端按 jsonb 存、按对象回），
 * 前端不要把条件再 `JSON.stringify` 一次——那会存成带引号的字符串，后端按
 * 「必须是 JSON 对象」拒掉（E10001）。
 */

/** 单个视图（对应后端 `PlanViewController.ViewResponse`）。 */
export interface PlanViewVO {
  id: number
  name: string
  criteria: Record<string, unknown>
}

/** 本人存的视图（按名称排序）。 */
export function fetchPlanViews(planId: number): Promise<PlanViewVO[]> {
  return request<PlanViewVO[]>({ url: `/plans/${planId}/views`, method: 'GET' })
}

/** 保存（同名覆盖，主键不变）。 */
export function savePlanView(
  planId: number,
  name: string,
  criteria: Record<string, unknown>,
): Promise<PlanViewVO> {
  return request<PlanViewVO>({
    url: `/plans/${planId}/views`,
    method: 'POST',
    data: { name, criteria },
  })
}

/**
 * 删除本人视图。
 *
 * <p>viewId 走路径参数：不是本人数值，也不是 0；后端对「不存在/已删/属于别人」
 * 一律回 403 E10003，调用方按「已经不在了」处理即可（本地也该移除）。
 */
export function deletePlanView(planId: number, viewId: number): Promise<void> {
  return request<void>({ url: `/plans/${planId}/views/${viewId}`, method: 'DELETE' })
}
