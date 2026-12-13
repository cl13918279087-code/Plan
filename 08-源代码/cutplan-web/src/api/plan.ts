import { request } from './client'
import type { PlanVO } from '@/types'

/**
 * 计划接口封装。
 *
 * <p>目前只有列表与详情两个读接口；计划的写入口属于计划管理流程（独立模块），
 * 不在这里开。
 */

/** 计划列表。 */
export function fetchPlans(): Promise<PlanVO[]> {
  return request<PlanVO[]>({ url: '/plans', method: 'GET' })
}

/** 计划详情。 */
export function fetchPlan(planId: number): Promise<PlanVO> {
  return request<PlanVO>({ url: `/plans/${planId}`, method: 'GET' })
}
