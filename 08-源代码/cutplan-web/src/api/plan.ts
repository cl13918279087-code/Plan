import { request } from './client'
import type { PlanVO } from '@/types'

/**
 * 计划接口封装。
 *
 * <p>目前只有列表与详情两个读接口；计划的写入口属于计划管理流程（独立模块），
 * 不在这里开。
 */

/**
 * 计划列表的分页包体。
 *
 * <p>后端只返回「我参与的计划」，形状与任务列表一致（total + items）。
 * 不要把它当裸数组用——D-14 就是按裸数组解包，页面永远显示 0 条。
 */
export interface PlanPage {
  total: number
  items: PlanVO[]
}

/** 计划列表（默认取了足够用的第一页）。 */
export function fetchPlans(page = 1, size = 50): Promise<PlanPage> {
  return request<PlanPage>({ url: `/plans?page=${page}&size=${size}`, method: 'GET' })
}

/** 计划详情。 */
export function fetchPlan(planId: number): Promise<PlanVO> {
  return request<PlanVO>({ url: `/plans/${planId}`, method: 'GET' })
}
