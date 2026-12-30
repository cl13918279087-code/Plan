/**
 * 实际时间（需求 V2.0 · 4.14.2，切片 S-15c）展示层口径。
 *
 * <p>校验只做「提交前能拦住」的那几类，真正的权威判据在服务端（E30227 原因必填、
 * E30228 顺序、E30229 已完成再打点）；这里拦不住的交给服务端报错，界面照实显示。
 */
import { toLocalInput } from './deadlineInput'

/** 状态判据：与后端「0% 未开始 / 1–99% 进行中 / 100% 已完成」同口径。 */
export interface ActualState {
  status: string
  progress: number
}

/** 两个自动打点按钮的可点性。 */
export interface ActualActions {
  canStart: boolean
  canFinish: boolean
}

/**
 * 是否已完成：status 与 progress 任一说到「完成了」就算完成。
 *
 * <p>不能只看 progress：里程碑达成与状态机推进可能只动其中一个，
 * 只看一边会让「已完成」的任务仍显示可打点，点了必被 E30229 挡回来。
 * 状态值只认后端 `TaskStatus` 的 `DONE`（S-70 修正：原写 `FINISHED`，
 * 该值不在枚举里、永远不成立，等于只看 progress）。
 * 注意：这里不对「开始」做去重禁用（重复点开始由服务端按既有语义处理）；
 * 已打点的时间由 `actualTimeText` 显示在按钮下方（S-33 起 VO 已透出）。
 */
function isFinished(state: ActualState): boolean {
  return state.status === 'DONE' || state.progress >= 100
}

/**
 * 「开始 / 完成」按钮可点性（汇总任务由服务端 E30204 挡，不在前端猜）。
 *
 * <p>「完成」对已取消任务也禁用：后端 `recordActualFinish` 对 `CANCELLED`
 * 直接抛 E10001（「已取消的任务不能记录实际完成」），点了必错；
 * 「开始」后端不拦已取消，故只禁「完成」，不替服务端加严。
 */
export function actualActions(state: ActualState): ActualActions {
  const finished = isFinished(state)
  return { canStart: !finished, canFinish: !finished && state.status !== 'CANCELLED' }
}

/**
 * 已打点时间的展示文案：本地时区 `YYYY-MM-DD HH:mm`；空值/非法时间给「未打点」。
 *
 * <p>只做展示不推算：没打点就是没打点，不能用计划时间或当前时间冒充。
 */
export function actualTimeText(iso: string | null | undefined): string {
  const local = toLocalInput(iso)
  return local ? local.replace('T', ' ') : '未打点'
}

/** 修正表单（时间已转 ISO，空串代表「不动这一项」由调用方转 null）。 */
export interface CorrectionInput {
  reason: string
  actualStart: string | null
  actualFinish: string | null
}

/** 修正原因长度上限（与后端 @Size(max = 500) 一致）。 */
export const REASON_MAX = 500

/**
 * 修正表单校验：返回空串表示通过，否则是给用户看的提示。
 *
 * <p>原因必填（空白也算没填）——这是 4.14.2「修正必进审计并注明原因」的入口守卫；
 * 顺序（开始不得晚于完成）与后端 E30228 同口径，先在界面拦住省一次往返。
 */
export function validateCorrection(input: CorrectionInput): string {
  const reason = input.reason.trim()
  if (!reason) {
    return '修正原因不能为空'
  }
  if (reason.length > REASON_MAX) {
    return `修正原因不能超过 ${REASON_MAX} 字`
  }
  if (input.actualStart && input.actualFinish) {
    const start = Date.parse(input.actualStart)
    const finish = Date.parse(input.actualFinish)
    if (!Number.isNaN(start) && !Number.isNaN(finish) && start > finish) {
      return '实际开始不能晚于实际完成'
    }
  }
  return ''
}
