import { request } from './client'
import type { ApplyResultVO, PreviewResultVO, UndoPreviewVO, UndoResultVO } from '@/types'

/**
 * 排程与撤销接口封装（A-10 / A-11 / A-12 / A-12b）。
 *
 * <p>预览与撤销预览都是**两步流程**的第一步：先看、再提交。
 * 令牌 5 分钟（重算）/ 3 分钟（撤销）过期，过期只能重新取——
 * 这不是限制，是为了让用户确认的东西一定是当下真实的状态。
 */

/** 变更种子：只给 taskPk 表示「改动已保存，只算级联」。 */
export interface SeedPayload {
  taskPk: number
  planStart?: string | null
  planFinish?: string | null
  durationMinutes?: number | null
}

/** A-10：重算预览（只算不落库）。 */
export function previewReschedule(planId: number, seeds: SeedPayload[],
                                  cause = 'MANUAL'): Promise<PreviewResultVO> {
  return request<PreviewResultVO>({
    url: `/plans/${planId}/reschedule/preview`,
    method: 'POST',
    data: { seeds, cause },
  })
}

/** A-11：应用重算（版本漂移会整体回滚并返回 409）。 */
export function applyReschedule(planId: number, previewToken: string,
                                acceptConflicts: boolean, remark?: string): Promise<ApplyResultVO> {
  return request<ApplyResultVO>({
    url: `/plans/${planId}/reschedule/apply`,
    method: 'POST',
    data: { previewToken, acceptConflicts, remark },
  })
}

/** A-12：撤销预览（只读，告诉用户将要回退什么）。 */
export function previewUndo(planId: number): Promise<UndoPreviewVO> {
  return request<UndoPreviewVO>({ url: `/plans/${planId}/undo/preview`, method: 'GET' })
}

/** A-12b：执行回退一步（必须带预览令牌与二次确认）。 */
export function executeUndo(planId: number, previewToken: string, changeSetId: number,
                            confirmed: boolean): Promise<UndoResultVO> {
  return request<UndoResultVO>({
    url: `/plans/${planId}/undo`,
    method: 'POST',
    data: { previewToken, changeSetId, confirmed },
  })
}

/**
 * 删依赖：前置在查询参数里（与建依赖同向——都是给后继加入边/删入边）。
 *
 * <p>服务端做幂等：边已不存在时返回 removedCount=0，不报错。
 */
export function removeDependency(successorPk: number, predecessorPk: number): Promise<unknown> {
  return request<unknown>({
    url: `/tasks/${successorPk}/dependencies`,
    method: 'DELETE',
    params: { predecessorPk },
  })
}

/** 建依赖结果。 */
export interface CreateDependencyResultVO {
  predecessorPk: number
  successorPk: number
  lagMinutes: number
}

/**
 * 建依赖：successor 在路径、predecessor 在体里。
 *
 * <p>自环/成环/重复全部由服务端判定（E30301/E30302/E30303）：
 * 前端再预判一套，两套判定迟早会不一致，而用户只会相信报错少的那套。
 */
export function createDependency(successorPk: number, predecessorPk: number,
                                lagMinutes = 0): Promise<CreateDependencyResultVO> {
  return request<CreateDependencyResultVO>({
    url: `/tasks/${successorPk}/dependencies`,
    method: 'POST',
    data: { predecessorPk, lagMinutes },
  })
}
