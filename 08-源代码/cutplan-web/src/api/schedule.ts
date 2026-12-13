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
